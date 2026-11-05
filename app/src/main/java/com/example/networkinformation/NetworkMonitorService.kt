package com.example.networkinformation

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.Calendar

/**
 * 全局核心前台常驻网络监控服务 (NetworkMonitorService)
 * - 唯一的网络数据协调中心 (SSOT)
 * - 深度联动 FlClash：采用与 Clash 完全相同的纯 HTTP 204 HEAD 握手测速，解决延迟差异过大问题
 * - 挂钟级 5 分钟 / 20 分钟强制定时调度引擎：
 *   1. 状态栏图标严格按小时内的分钟周期强制轮播：
 *      - 国内网络模式：强制固定只显示 1:1 绝对正方形中国国旗 (🇨🇳)，绝不轮播为字母/色块/数字！
 *      - 国外网络模式：
 *        - 每个小时的第 05, 25, 45 分钟 -> 强制显示国家字母代码 (如 US, JP 等)
 *        - 每个小时的第 10, 30, 50 分钟 -> 强制显示 1:1 正方形大国旗 (Square Flags 官方库)
 *        - 每个小时的第 15, 35, 55 分钟 -> 强制显示延迟色块九宫格 (满画幅 188x188)
 *        - 每个小时的第 00, 20, 40 分钟 -> 强制显示超大纯数字延迟 (无 ms)
 *   2. 数据刷新节奏：
 *      - 每 5 分钟整点：轻量测速，同一 IP 未变动直接复用当前权威数据，绝不无故重新加载或篡改地址；
 *      - 每第 20 分钟整点 (00, 20, 40 分)：触发全量 IP、地址与归属地刷新并测速；
 *   3. 自动回补联动：全量刷新或代理接入时，后台自动异步回补历史直连标记中未识别的 IP。
 */
class NetworkMonitorService : Service() {

    private val CHANNEL_ID = "network_info_channel_v3"
    private val NOTIFICATION_ID = 1001
    private val TAG = "NetMonitorService"

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var keyguardManager: KeyguardManager
    private lateinit var powerManager: PowerManager

    private var masterScheduleJob: Job? = null
    private var updateJob: Job? = null
    private var networkChangeDebounceJob: Job? = null
    private var rotationStep: Int = 3 // 默认从数字/初始状态对齐

    private var lastFullFetchTime = 0L
    private var isFlClashVpnActive = false

    companion object {
        var isServiceRunning: Boolean = false
        var currentIpInfo: IpInfo? = null
        var currentDisplayModel: NetworkDisplayModel? = null
        var currentRttMs: Long = -1L

        var onModelUpdated: ((NetworkDisplayModel) -> Unit)? = null

        const val ACTION_REFRESH_ICON = "com.example.networkinformation.REFRESH_ICON"
        const val ACTION_MANUAL_REFRESH = "com.example.networkinformation.MANUAL_REFRESH"
        const val ACTION_STOP_SERVICE = "com.example.networkinformation.ACTION_STOP_SERVICE"

        const val FLCLASH_PACKAGE_NAME = "com.fclash.app"

        fun requestManualRefresh(context: Context) {
            val intent = Intent(context, NetworkMonitorService::class.java).apply {
                action = ACTION_MANUAL_REFRESH
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun isFlClashInstalled(context: Context): Boolean {
            return try {
                context.packageManager.getPackageInfo(FLCLASH_PACKAGE_NAME, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

        fun calculateRotationStep(minute: Int): Int {
            val m = minute % 20
            return when {
                m in 5 until 10 -> 0
                m in 10 until 15 -> 1
                m in 15 until 20 -> 2
                else -> 3
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_ON -> {
                    Log.i(TAG, "检测到屏幕点亮/解锁瞬间，立即清除缓存并全量同步刷新全部终端")
                    val curMin = Calendar.getInstance().get(Calendar.MINUTE)
                    rotationStep = calculateRotationStep(curMin)

                    triggerFullNetworkRefresh(forceClearCache = true)
                    startMasterScheduler(reset = false)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    stopMasterScheduler()
                }
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            triggerDebouncedNetworkRefresh("网络物理连通")
        }

        override fun onLost(network: Network) {
            currentRttMs = -1L
            val offlineInfo = IpInfo(
                ip = "网络断开中...",
                countryCode = "NC",
                countryName = "离线",
                regionName = "",
                cityName = "",
                districtName = "",
                isp = "正在切换链路",
                apiSource = "系统监听"
            )
            publishNewInfo(offlineInfo, currentRttMs, rotationStep)
            triggerDebouncedNetworkRefresh("网络链路断开")
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val hasVpn = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            if (hasVpn != isFlClashVpnActive) {
                isFlClashVpnActive = hasVpn
                val actionTag = if (hasVpn) "FlClash 代理通道已接入" else "FlClash 代理已断开"
                Log.i(TAG, "[$actionTag] 触发联动重新探测")
                triggerDebouncedNetworkRefresh(actionTag)
            } else if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                triggerDebouncedNetworkRefresh("网络通路校验通过")
            }
        }
    }

    private fun triggerDebouncedNetworkRefresh(reason: String) {
        networkChangeDebounceJob?.cancel()
        networkChangeDebounceJob = serviceScope.launch {
            delay(500L) // 500ms 智能防抖
            Log.i(TAG, "[$reason] 防抖结束，立即执行全量 IP 与网络探测")
            triggerFullNetworkRefresh(forceClearCache = true)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager

        GeoDataManager.triggerBackgroundSync(this)
        SquareFlagManager.forceMountAndCacheMajorFlags(this)
        createNotificationChannel()

        val curMin = Calendar.getInstance().get(Calendar.MINUTE)
        rotationStep = calculateRotationStep(curMin)

        val initialModel = currentDisplayModel ?: getPersistedDisplayModel()
        currentDisplayModel = initialModel

        promoteToForeground(buildNotification(initialModel, getIconModePreference(), rotationStep))
        registerNetworkCallback()
        registerScreenReceiver()

        triggerFullNetworkRefresh(forceClearCache = true)
        startMasterScheduler(reset = true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            isServiceRunning = false
            stopMasterScheduler()
            updateJob?.cancel()
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                }
                val nm = getSystemService(NotificationManager::class.java)
                nm?.cancel(NOTIFICATION_ID)
            } catch (_: Exception) {}
            stopSelf()
            return START_NOT_STICKY
        }

        isServiceRunning = true

        val curMin = Calendar.getInstance().get(Calendar.MINUTE)
        rotationStep = calculateRotationStep(curMin)

        val model = currentDisplayModel ?: getPersistedDisplayModel()
        currentDisplayModel = model
        promoteToForeground(buildNotification(model, getIconModePreference(), rotationStep))

        when (intent?.action) {
            ACTION_REFRESH_ICON -> {
                forceUpdateNotification(model, rotationStep)
            }
            ACTION_MANUAL_REFRESH -> {
                triggerFullNetworkRefresh(forceClearCache = true)
            }
            else -> {
                startMasterScheduler(reset = false)
            }
        }
        return START_STICKY
    }

    private fun promoteToForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            try {
                startForeground(NOTIFICATION_ID, notification)
            } catch (inner: Exception) {
                Log.e(TAG, "Fatal: Cannot promote to foreground", inner)
            }
        }
    }

    private fun startMasterScheduler(reset: Boolean = false) {
        if (!isServiceRunning) {
            stopMasterScheduler()
            return
        }

        if (reset) {
            stopMasterScheduler()
        }

        if (masterScheduleJob?.isActive == true) {
            return
        }

        masterScheduleJob = serviceScope.launch(Dispatchers.Default) {
            while (isActive && isServiceRunning) {
                val cal = Calendar.getInstance()
                val minute = cal.get(Calendar.MINUTE)
                val second = cal.get(Calendar.SECOND)
                val millis = cal.get(Calendar.MILLISECOND)

                val nextMin = ((minute / 5) + 1) * 5
                val waitMs = (((nextMin - minute) * 60L - second) * 1000L - millis).coerceIn(1000L, 305000L)

                delay(waitMs)

                val tickCal = Calendar.getInstance()
                val curMin = tickCal.get(Calendar.MINUTE)
                val step = calculateRotationStep(curMin)
                rotationStep = step

                val is20MinMark = (curMin % 20 == 0)

                val isInteractive = powerManager.isInteractive
                val isLocked = keyguardManager.isKeyguardLocked
                if (!isInteractive || isLocked) {
                    continue
                }

                try {
                    if (is20MinMark) {
                        Log.i(TAG, "【第 $curMin 分钟整点】执行每 20 分钟全量 IP/归属地刷新与测速，状态栏步进: $step")
                        triggerFullNetworkRefresh(forceClearCache = false)
                    } else {
                        Log.i(TAG, "【第 $curMin 分钟整点】执行每 5 分钟轻量延迟测速，状态栏步进: $step")
                        refreshLatencyOnly(step)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "主调度器执行异常", e)
                }
            }
        }
    }

    private fun stopMasterScheduler() {
        masterScheduleJob?.cancel()
        masterScheduleJob = null
    }

    private fun refreshLatencyOnly(step: Int) {
        serviceScope.launch {
            try {
                val detectedIp = withContext(Dispatchers.IO) {
                    IpFetcher.quickProbeCurrentIp()
                }

                val currentInfo: IpInfo
                if (currentIpInfo != null && !detectedIp.isNullOrBlank() && detectedIp == currentIpInfo?.ip) {
                    currentInfo = currentIpInfo!!
                } else if (!detectedIp.isNullOrBlank() && detectedIp != "未连接") {
                    val cachedRecord = GeoDataManager.getIpSbRecord(this@NetworkMonitorService, detectedIp)
                    if (cachedRecord != null && GeoDataManager.isQueriedToday(cachedRecord)) {
                        Log.i(TAG, "【延迟更新联动】同 IP 当日已向 IP.SB 查询过，采用权威缓存: $detectedIp")
                        currentInfo = GeoDataManager.cacheRecordToIpInfo(cachedRecord)
                    } else {
                        Log.i(TAG, "【延迟更新联动】IP 变动或未见当日记录，向 IP.SB 发起全新查询: $detectedIp")
                        currentInfo = withContext(Dispatchers.IO) {
                            IpFetcher.fetchIpInfo(this@NetworkMonitorService)
                        }
                    }
                } else {
                    currentInfo = currentIpInfo ?: getPersistedDisplayModel().let {
                        IpInfo(it.ip, it.countryCode, it.countryZh, "", "", "", it.ispName, it.apiSource, it.asn)
                    }
                }

                val latestRtt = executeProxyAlignedPing()
                if (latestRtt > 0) {
                    currentRttMs = latestRtt
                }

                publishNewInfo(currentInfo, currentRttMs, forcedStep = step)
            } catch (e: Exception) {
                Log.w(TAG, "测速更新异常: ${e.message}")
            }
        }
    }

    private fun triggerFullNetworkRefresh(forceClearCache: Boolean) {
        updateJob?.cancel()
        updateJob = serviceScope.launch {
            try {
                if (forceClearCache) {
                    IpFetcher.clearCache()
                }
                lastFullFetchTime = System.currentTimeMillis()

                val newIpInfo = IpFetcher.fetchIpInfo(this@NetworkMonitorService)

                val newRtt = executeProxyAlignedPing()
                if (newRtt > 0) {
                    currentRttMs = newRtt
                }

                publishNewInfo(newIpInfo, currentRttMs, rotationStep)

                serviceScope.launch {
                    IpFetcher.resolvePendingIpsIfPossible(this@NetworkMonitorService)
                }
            } catch (e: Exception) {
                Log.e(TAG, "全量网络探测异常", e)
            }
        }
    }

    private suspend fun executeProxyAlignedPing(): Long = withContext(Dispatchers.IO) {
        val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val routeMode = prefs.getInt("route_mode", IpFetcher.MODE_AUTO)
        val info = currentIpInfo

        val isChinaDirect = (routeMode == IpFetcher.MODE_DOMESTIC ||
                (routeMode == IpFetcher.MODE_AUTO && info?.countryCode?.uppercase()?.trim() == "CN")) && !isFlClashVpnActive

        if (isChinaDirect) {
            return@withContext -1L
        }

        val targetUrl = "http://cp.cloudflare.com/generate_204"

        val rttThroughClash = measureWithProxy(targetUrl, "127.0.0.1", 7890)
        if (rttThroughClash in 1L..3500L) {
            return@withContext rttThroughClash
        }

        val rttDirect = measureOnce(targetUrl)
        if (rttDirect in 1L..3500L) {
            return@withContext rttDirect
        }

        -1L
    }

    private fun measureWithProxy(targetUrl: String, host: String, port: Int): Long {
        var conn: HttpURLConnection? = null
        val start = System.currentTimeMillis()
        return try {
            val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
            val url = URL(targetUrl)
            conn = (url.openConnection(proxy) as HttpURLConnection).apply {
                connectTimeout = 1200
                readTimeout = 1200
                requestMethod = "HEAD"
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "curl/8.4.0")
                setRequestProperty("Connection", "close")
            }
            val code = conn.responseCode
            val cost = System.currentTimeMillis() - start
            if (code in 200..399) cost else -1L
        } catch (_: Exception) {
            -1L
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun measureOnce(targetUrl: String): Long {
        var conn: HttpURLConnection? = null
        val start = System.currentTimeMillis()
        return try {
            val url = URL(targetUrl)
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1200
                readTimeout = 1200
                requestMethod = "HEAD"
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "curl/8.4.0")
                setRequestProperty("Connection", "close")
            }
            val code = conn.responseCode
            val cost = System.currentTimeMillis() - start
            if (code in 200..399) cost else -1L
        } catch (_: Exception) {
            -1L
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun publishNewInfo(info: IpInfo, rttMs: Long, forcedStep: Int? = null) {
        currentIpInfo = info
        val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val routeMode = prefs.getInt("route_mode", IpFetcher.MODE_AUTO)

        val model = NetworkFormatter.buildDisplayModel(info, rttMs, routeMode)
        currentDisplayModel = model

        saveDisplayModelToDisk(model)

        forceUpdateNotification(model, forcedStep)

        serviceScope.launch(Dispatchers.Main) {
            try {
                onModelUpdated?.invoke(model)
            } catch (_: Exception) {}
        }

        NetworkWidgetProvider.updateAllWidgets(this, model)
    }

    private fun forceUpdateNotification(model: NetworkDisplayModel, forcedStep: Int? = null) {
        try {
            val stepToUse = forcedStep ?: rotationStep
            val notification = buildNotification(model, 4, stepToUse)
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager?.notify(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.e(TAG, "通知栏刷新失败", e)
        }
    }

    private fun getIconModePreference(): Int {
        val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        return prefs.getInt("icon_mode", 4)
    }

    /**
     * 构建下拉栏常驻通知与状态栏动态轮播图标
     * 【通知栏纯净化】：彻底移除 setLargeIcon 重复大图标，恢复纯净双行居中卡片
     */
    private fun buildNotification(model: NetworkDisplayModel, iconMode: Int, step: Int): Notification {
        val effectiveMode = if (iconMode == 4) step else iconMode
        val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val routeMode = prefs.getInt("route_mode", IpFetcher.MODE_AUTO)

        // 【绝不动摇的最高铁律】：一旦处于国内网络或国内代码，不管轮换或各种要求，一概强制只显示 1:1 中国国旗！
        val isChinaDomestic = model.isDomestic ||
                (model.resolvedCountryCode.uppercase().trim() == "CN") ||
                (routeMode == IpFetcher.MODE_DOMESTIC)

        val smallIconBitmap = try {
            if (isChinaDomestic) {
                // 国内网络下无视任何模式与轮换，状态栏强制只显示 1:1 绝对正方形中国国旗
                IconHelper.drawFlagOrTextIcon("", "CN", this)
            } else {
                when (effectiveMode % 4) {
                    0 -> IconHelper.drawTextIcon(model.resolvedCountryCode) // 第 05, 25, 45 分: 两位标准代码 (US, JP, etc.)
                    1 -> IconHelper.drawFlagOrTextIcon(model.flagEmoji, model.resolvedCountryCode, this) // 第 10, 30, 50 分: 饱满大国旗 (Square Flags 本地库)
                    2 -> IconHelper.drawPingQualityGridIcon(model.latencyMs) // 第 15, 35, 55 分: 延迟九宫格
                    3 -> IconHelper.drawLatencyIcon(model.latencyMs) // 第 00, 20, 40 分: 纯数字超大延迟
                    else -> IconHelper.drawTextIcon(model.resolvedCountryCode)
                }
            }
        } catch (_: Exception) {
            null
        }

        val asnTag = if (model.asn.isNotBlank()) " (${model.asn})" else ""
        val vpnTag = if (isFlClashVpnActive) " [FlClash]" else ""
        val pureLatency = if (model.latencyMs >= 0) "${model.latencyMs}" else "--"

        val line1Content = if (isChinaDomestic && !isFlClashVpnActive) {
            "${model.ip} · 直连"
        } else {
            "${model.ip} · $pureLatency$vpnTag"
        }

        val line2Content = "${model.simplifiedLocation} · ${model.ispName}$asnTag"

        val line1Sp = when {
            line1Content.length <= 22 -> 18.5f
            line1Content.length <= 30 -> 17.0f
            line1Content.length <= 38 -> 15.5f
            else -> 14.0f
        }

        val line2Sp = when {
            line2Content.length <= 28 -> 14.0f
            line2Content.length <= 36 -> 13.0f
            line2Content.length <= 44 -> 12.0f
            else -> 11.0f
        }

        val refreshIntent = Intent(this, NetworkMonitorService::class.java).apply {
            action = ACTION_MANUAL_REFRESH
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val refreshPendingIntent = PendingIntent.getService(this, 1002, refreshIntent, flags)

        val remoteViews = RemoteViews(packageName, R.layout.notification_custom).apply {
            setTextViewText(R.id.tv_line1, line1Content)
            setTextViewText(R.id.tv_line2, line2Content)
            setTextViewTextSize(R.id.tv_line1, android.util.TypedValue.COMPLEX_UNIT_SP, line1Sp)
            setTextViewTextSize(R.id.tv_line2, android.util.TypedValue.COMPLEX_UNIT_SP, line2Sp)
            setOnClickPendingIntent(android.R.id.background, refreshPendingIntent)
        }

        val contentIntent = if (isFlClashVpnActive && isFlClashInstalled(this)) {
            packageManager.getLaunchIntentForPackage(FLCLASH_PACKAGE_NAME) ?: Intent(this, MainActivity::class.java)
        } else {
            Intent(this, MainActivity::class.java)
        }.apply {
            this.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val mainPendingIntent = PendingIntent.getActivity(this, 1001, contentIntent, flags)

        // 彻底移除 setLargeIcon 调用，杜绝下拉通知栏右侧多出重复的大图标
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(line1Content)
            .setContentText(line2Content)
            .setCustomContentView(remoteViews)
            .setCustomBigContentView(remoteViews)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setContentIntent(mainPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)

        if (smallIconBitmap != null) {
            builder.setSmallIcon(IconCompat.createWithBitmap(smallIconBitmap))
        } else {
            builder.setSmallIcon(R.mipmap.ic_launcher)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        }

        return builder.build()
    }

    private fun saveDisplayModelToDisk(model: NetworkDisplayModel) {
        try {
            val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
            prefs.edit().apply {
                putString("cached_ip", model.ip)
                putString("cached_ip_ver", model.ipVersion)
                putString("cached_flag", model.flagEmoji)
                putString("cached_country_zh", model.countryZh)
                putString("cached_country_en", model.countryEn)
                putString("cached_continent", model.continent)
                putString("cached_loc_zh", model.locationZh)
                putString("cached_loc_en", model.locationEn)
                putString("cached_loc_simplified", model.simplifiedLocation)
                putString("cached_isp", model.ispName)
                putString("cached_asn", model.asn)
                putLong("cached_latency_ms", model.latencyMs)
                putString("cached_latency_text", model.latencyText)
                putString("cached_quality_text", model.qualityText)
                putBoolean("cached_is_domestic", model.isDomestic)
                putString("cached_api_source", model.apiSource)
                apply()
            }
        } catch (_: Exception) {}
    }

    private fun getPersistedDisplayModel(): NetworkDisplayModel {
        val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val ip = prefs.getString("cached_ip", "") ?: ""
        if (ip.isNotBlank() && ip != "未连接") {
            return NetworkDisplayModel(
                ip = ip,
                ipVersion = prefs.getString("cached_ip_ver", "IPv4") ?: "IPv4",
                flagEmoji = prefs.getString("cached_flag", "🇨🇳") ?: "🇨🇳",
                countryZh = prefs.getString("cached_country_zh", "中国") ?: "中国",
                countryEn = prefs.getString("cached_country_en", "China") ?: "China",
                continent = prefs.getString("cached_continent", "亚洲 (AS)") ?: "亚洲 (AS)",
                locationZh = prefs.getString("cached_loc_zh", "中国") ?: "中国",
                locationEn = prefs.getString("cached_loc_en", "China, CN") ?: "China, CN",
                simplifiedLocation = prefs.getString("cached_loc_simplified", "") ?: (prefs.getString("cached_loc_zh", "中国") ?: "中国"),
                ispName = prefs.getString("cached_isp", "网络连接") ?: "网络连接",
                asn = prefs.getString("cached_asn", "") ?: "",
                latencyMs = prefs.getLong("cached_latency_ms", -1L),
                latencyText = prefs.getString("cached_latency_text", "检测中") ?: "检测中",
                qualityText = prefs.getString("cached_quality_text", "检测中") ?: "检测中",
                isDomestic = prefs.getBoolean("cached_is_domestic", true),
                apiSource = prefs.getString("cached_api_source", "系统缓存") ?: "系统缓存"
            )
        }
        return NetworkDisplayModel.createPlaceholder()
    }

    private fun registerNetworkCallback() {
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        connectivityManager.registerNetworkCallback(request, networkCallback)
    }

    private fun registerScreenReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "网络节点常驻通知",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isServiceRunning = false
        stopMasterScheduler()
        updateJob?.cancel()
        networkChangeDebounceJob?.cancel()
        serviceScope.cancel()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.cancel(NOTIFICATION_ID)
            connectivityManager.unregisterNetworkCallback(networkCallback)
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
