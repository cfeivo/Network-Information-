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
 *      - 每个小时的第 05, 25, 45 分钟 -> 强制显示国家字母代码 (如 US, JP, CN)
 *      - 每个小时的第 10, 30, 50 分钟 -> 强制显示饱满大国旗 (如 🇺🇸, 🇯🇵, 🇨🇳)
 *      - 每个小时的第 15, 35, 55 分钟 -> 强制显示延迟色块九宫格
 *      - 每个小时的第 00, 20, 40 分钟 -> 强制显示超大纯数字延迟 (无 ms)
 *   2. 数据刷新节奏：
 *      - 每 5 分钟整点：只刷新延迟 (Ping 测速)，不发起庞大的 IP/归属地网络查询，极大节约流量与电量；
 *      - 每第 20 分钟整点 (00, 20, 40 分)：触发全量 IP、地址与归属地刷新并测速；
 *      - 重叠时间点 (00, 20, 40 分)：技术串行化处理，先探 IP 位置再测延迟，一次性统一更新，绝对避免冲突与崩溃；
 *   3. 四大例外事件 (立即清除缓存并全量刷新)：
 *      - 首次打开应用 / 服务刚启动
 *      - 明显的网络切换 (物理网卡或代理通道断开/接入)
 *      - 手动点击刷新 (通知栏/小组件/主界面)
 *      - 手机从锁屏或息屏状态恢复到屏幕解锁/点亮瞬间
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

        /**
         * 根据当前挂钟分钟计算当前应该展示的步进：
         * - 第 05, 25, 45 分钟 -> 0 (字母)
         * - 第 10, 30, 50 分钟 -> 1 (国旗)
         * - 第 15, 35, 55 分钟 -> 2 (色块)
         * - 第 00, 20, 40 分钟 -> 3 (数字)
         */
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

    /**
     * 屏幕恢复点亮与解锁监听器：
     * 【强制要求】：从锁屏或息屏状态恢复后，立即清空缓存并同步刷新终端！
     */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_ON -> {
                    Log.i(TAG, "检测到屏幕点亮/解锁瞬间，立即清除缓存并全量同步刷新全部终端")
                    val curMin = Calendar.getInstance().get(Calendar.MINUTE)
                    rotationStep = calculateRotationStep(curMin)

                    // 立即全量重探与测速
                    triggerFullNetworkRefresh(forceClearCache = true)
                    // 重新对齐主调度器
                    startMasterScheduler(reset = false)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    stopMasterScheduler()
                }
            }
        }
    }

    /**
     * 监听底层网卡与代理状态变动
     */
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
        createNotificationChannel()

        val curMin = Calendar.getInstance().get(Calendar.MINUTE)
        rotationStep = calculateRotationStep(curMin)

        val initialModel = currentDisplayModel ?: getPersistedDisplayModel()
        currentDisplayModel = initialModel

        promoteToForeground(buildNotification(initialModel, getIconModePreference(), rotationStep))
        registerNetworkCallback()
        registerScreenReceiver()

        // 首次启动应用：立即执行全量刷新并启动 5分钟/20分钟 整点主节拍器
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
                // 手动点击刷新：立即清空缓存并全量重新探测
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

    /**
     * 全局主调度引擎 (Master Periodic Scheduler)
     * 严格依照真实挂钟秒级对齐：
     * 1. 状态栏图标轮播周期：
     *    - 05, 25, 45分 -> 字母
     *    - 10, 30, 50分 -> 国旗
     *    - 15, 35, 55分 -> 色块
     *    - 00, 20, 40分 -> 数字
     * 2. 数据更新周期：
     *    - 每 5 分钟整点：只测速刷新延迟，更新色块/数字；
     *    - 每第 20 分钟整点 (00, 20, 40分)：触发全量 IP 与归属地探测，并串行测速；
     */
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

                // 计算到下一个 5 分钟整点 (00, 05, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55 分) 的毫秒差
                val nextMin = ((minute / 5) + 1) * 5
                val waitMs = (((nextMin - minute) * 60L - second) * 1000L - millis).coerceIn(1000L, 305000L)

                delay(waitMs)

                // 唤醒到达 5 分钟整点
                val tickCal = Calendar.getInstance()
                val curMin = tickCal.get(Calendar.MINUTE)
                val step = calculateRotationStep(curMin)
                rotationStep = step

                val is20MinMark = (curMin % 20 == 0)

                // 息屏或锁屏状态下不发起网络消耗，等待亮屏解锁时瞬间全量触发
                val isInteractive = powerManager.isInteractive
                val isLocked = keyguardManager.isKeyguardLocked
                if (!isInteractive || isLocked) {
                    continue
                }

                try {
                    if (is20MinMark) {
                        // 第 20 分钟整点 (00, 20, 40分)：全量刷新 IP、地址与测速 (重叠技术串行合并处理，绝不崩溃)
                        Log.i(TAG, "【第 $curMin 分钟整点】执行每 20 分钟全量 IP/归属地刷新与测速，状态栏步进: $step (数字)")
                        triggerFullNetworkRefresh(forceClearCache = false)
                    } else {
                        // 每 5 分钟整点 (05, 10, 15, 25, 30, 35, 45, 50, 55分)：只刷新延迟，保持地址与位置不变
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

    /**
     * 轻量仅测速刷新接口 (每 5 分钟调用，绝不重新拉取 IP 和地址，节约流量)
     */
    private fun refreshLatencyOnly(step: Int) {
        serviceScope.launch {
            try {
                val latestRtt = executeProxyAlignedPing()
                if (latestRtt > 0) {
                    currentRttMs = latestRtt
                }
                val currentInfo = currentIpInfo ?: getPersistedDisplayModel().let {
                    IpInfo(it.ip, it.countryCode, it.countryZh, "", "", "", it.ispName, it.apiSource, it.asn)
                }
                publishNewInfo(currentInfo, currentRttMs, forcedStep = step)
            } catch (e: Exception) {
                Log.w(TAG, "轻量测速更新异常: ${e.message}")
            }
        }
    }
    /**
     * 全量刷新接口 (每 20 分钟整点 或 四大特殊事件时调用)
     * 技术串行化处理：先获取 IP 与位置，后通过通道测速，单管道发布，彻底杜绝并发冲突与崩溃！
     */
    private fun triggerFullNetworkRefresh(forceClearCache: Boolean) {
        updateJob?.cancel()
        updateJob = serviceScope.launch {
            try {
                if (forceClearCache) {
                    IpFetcher.clearCache()
                }
                lastFullFetchTime = System.currentTimeMillis()

                // 1. 获取完整 IP、归属地、运营商
                val newIpInfo = IpFetcher.fetchIpInfo(this@NetworkMonitorService)

                // 2. 紧接着测速对齐延迟
                val newRtt = executeProxyAlignedPing()
                if (newRtt > 0) {
                    currentRttMs = newRtt
                }

                // 3. 统一构建并分发
                publishNewInfo(newIpInfo, currentRttMs, rotationStep)
            } catch (e: Exception) {
                Log.e(TAG, "全量网络探测异常", e)
            }
        }
    }

    /**
     * 与 ClashMeta / FlClash 纯 HTTP 204 HEAD 握手时延对齐
     */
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

    /**
     * 核心统一分发接口 (Single Source of Truth, SSOT)
     */
    private fun publishNewInfo(info: IpInfo, rttMs: Long, forcedStep: Int? = null) {
        currentIpInfo = info
        val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val routeMode = prefs.getInt("route_mode", IpFetcher.MODE_AUTO)

        val model = NetworkFormatter.buildDisplayModel(info, rttMs, routeMode)
        currentDisplayModel = model

        saveDisplayModelToDisk(model)

        // 1. 立即同步刷新通知栏与状态栏 (支持强制步进)
        forceUpdateNotification(model, forcedStep)

        // 2. 立即同步通知主界面
        serviceScope.launch(Dispatchers.Main) {
            try {
                onModelUpdated?.invoke(model)
            } catch (_: Exception) {}
        }

        // 3. 立即同步刷新全部桌面小组件 (透明款、胶囊款、状态卡片款)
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
     * 【优化下拉栏】：去除 [IPv4]、去除右侧占位大国旗，排版纯净对称，大字号科技感
     * - 第一行：45.89.232.136 · 796 🇯🇵
     * - 第二行：Tokyo, JP · 绿云VPS (AS3258)
     */
    private fun buildNotification(model: NetworkDisplayModel, iconMode: Int, step: Int): Notification {
        val effectiveMode = if (iconMode == 4) step else iconMode

        val smallIconBitmap = try {
            when (effectiveMode % 4) {
                0 -> IconHelper.drawTextIcon(model.resolvedCountryCode) // 第 05, 25, 45 分: 两位标准代码 (US, JP, CN, etc.)
                1 -> IconHelper.drawFlagOrTextIcon(model.flagEmoji, model.resolvedCountryCode) // 第 10, 30, 50 分: 饱满大国旗
                2 -> IconHelper.drawPingQualityGridIcon(model.latencyMs) // 第 15, 35, 55 分: 延迟九宫格
                3 -> IconHelper.drawLatencyIcon(model.latencyMs) // 第 00, 20, 40 分: 纯数字超大延迟
                else -> IconHelper.drawTextIcon(model.resolvedCountryCode)
            }
        } catch (_: Exception) {
            null
        }

        val asnTag = if (model.asn.isNotBlank()) " (${model.asn})" else ""
        val vpnTag = if (isFlClashVpnActive) " [FlClash]" else ""
        val pureLatency = if (model.latencyMs >= 0) "${model.latencyMs}" else "--"

        // 移除 [IPv4] 与简陋 emoji，极致纯粹科技风
        val line1Content = if (model.isDomestic && !isFlClashVpnActive) {
            "${model.ip} · 直连"
        } else {
            "${model.ip} · $pureLatency ${model.flagEmoji}$vpnTag"
        }

        val line2Content = "${model.locationEn} · ${model.ispName}$asnTag"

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
