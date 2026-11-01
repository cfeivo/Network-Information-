package com.example.networkinformation

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * 主界面 Activity (MainActivity)
 * - 纯响应式 UI：直接绑定并消费来自 NetworkMonitorService 的全局唯一 NetworkDisplayModel
 * - 彻底移除高延迟的网络翻译请求与静态硬编码列表
 * - 主界面、通知栏与桌面小组件数据与格式 100% 同步完全一致
 */
class MainActivity : AppCompatActivity() {

    private lateinit var cardIpInfo: MaterialCardView
    private lateinit var tvServiceStatusBadge: TextView
    private lateinit var tvContinentBadge: TextView
    private lateinit var tvCountryZhBadge: TextView
    private lateinit var tvCountryEnBadge: TextView
    private lateinit var tvCountryFlag: TextView

    private lateinit var tvIp: TextView
    private lateinit var tvProtocolBadge: TextView
    private lateinit var tvLatencyBadge: TextView

    private lateinit var tvLocationAndIsp: TextView
    private lateinit var tvLocalNetworkInfo: TextView
    private lateinit var tvGateway: TextView
    private lateinit var tvGatewayAndSource: TextView

    private lateinit var tvServiceControlTip: TextView
    private lateinit var btnControlStart: MaterialButton
    private lateinit var btnControlStop: MaterialButton
    private lateinit var btnControlRefresh: MaterialButton

    private lateinit var btnRouteAuto: MaterialButton
    private lateinit var btnRouteVps: MaterialButton
    private lateinit var btnRouteDomestic: MaterialButton

    private lateinit var tvModeTip: TextView
    private lateinit var btnModeText: MaterialButton
    private lateinit var btnModeFlag: MaterialButton
    private lateinit var btnModeGrid: MaterialButton
    private lateinit var btnModeNumber: MaterialButton
    private lateinit var btnModeShow: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashHandler.init(this)
        setContentView(R.layout.activity_main)

        initViews()
        setupListeners()
        updateRouteModeSelection()
        updateIconModeSelection()

        checkAndRequestNotificationPermission()

        NetworkMonitorService.onModelUpdated = { model ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    displayModel(model)
                    updateServiceButtonState()
                }
            }
        }

        if (!NetworkMonitorService.isServiceRunning) {
            startMonitorService()
        } else {
            updateServiceButtonState()
        }

        val initialModel = NetworkMonitorService.currentDisplayModel ?: NetworkDisplayModel.createPlaceholder()
        displayModel(initialModel)

        NetworkMonitorService.requestManualRefresh(this)
    }

    override fun onResume() {
        super.onResume()
        updateServiceButtonState()
        val currentModel = NetworkMonitorService.currentDisplayModel ?: NetworkDisplayModel.createPlaceholder()
        displayModel(currentModel)
    }

    private fun checkAndRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }

    private fun initViews() {
        cardIpInfo = findViewById(R.id.cardIpInfo)
        tvServiceStatusBadge = findViewById(R.id.tvServiceStatusBadge)
        tvContinentBadge = findViewById(R.id.tvContinentBadge)
        tvCountryZhBadge = findViewById(R.id.tvCountryZhBadge)
        tvCountryEnBadge = findViewById(R.id.tvCountryEnBadge)
        tvCountryFlag = findViewById(R.id.tvCountryFlag)

        tvIp = findViewById(R.id.tvIp)
        tvProtocolBadge = findViewById(R.id.tvProtocolBadge)
        tvLatencyBadge = findViewById(R.id.tvLatencyBadge)

        tvLocationAndIsp = findViewById(R.id.tvLocationAndIsp)
        tvLocalNetworkInfo = findViewById(R.id.tvLocalNetworkInfo)
        tvGateway = findViewById(R.id.tvGateway)
        tvGatewayAndSource = findViewById(R.id.tvGatewayAndSource)

        tvServiceControlTip = findViewById(R.id.tvServiceControlTip)
        btnControlStart = findViewById(R.id.btnControlStart)
        btnControlStop = findViewById(R.id.btnControlStop)
        btnControlRefresh = findViewById(R.id.btnControlRefresh)

        btnRouteAuto = findViewById(R.id.btnRouteAuto)
        btnRouteVps = findViewById(R.id.btnRouteVps)
        btnRouteDomestic = findViewById(R.id.btnRouteDomestic)

        tvModeTip = findViewById(R.id.tvModeTip)
        btnModeText = findViewById(R.id.btnModeText)
        btnModeFlag = findViewById(R.id.btnModeFlag)
        btnModeGrid = findViewById(R.id.btnModeGrid)
        btnModeNumber = findViewById(R.id.btnModeNumber)
        btnModeShow = findViewById(R.id.btnModeShow)
    }

    private fun setupListeners() {
        btnControlStart.setOnClickListener {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (!NetworkMonitorService.isServiceRunning) {
                startMonitorService()
            } else {
                Toast.makeText(this, "监控服务已在运行中", Toast.LENGTH_SHORT).show()
            }
        }

        btnControlStop.setOnClickListener {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (NetworkMonitorService.isServiceRunning) {
                stopMonitorService()
            } else {
                Toast.makeText(this, "监控服务当前未运行", Toast.LENGTH_SHORT).show()
            }
        }

        btnControlRefresh.setOnClickListener {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            Toast.makeText(this, "正在重新探测节点与测速...", Toast.LENGTH_SHORT).show()
            NetworkMonitorService.requestManualRefresh(this)
        }

        btnRouteAuto.setOnClickListener { selectRouteMode(IpFetcher.MODE_AUTO) }
        btnRouteVps.setOnClickListener { selectRouteMode(IpFetcher.MODE_VPS) }
        btnRouteDomestic.setOnClickListener { selectRouteMode(IpFetcher.MODE_DOMESTIC) }

        btnModeText.setOnClickListener { selectIconMode(0) }
        btnModeFlag.setOnClickListener { selectIconMode(1) }
        btnModeGrid.setOnClickListener { selectIconMode(2) }
        btnModeNumber.setOnClickListener { selectIconMode(3) }
        btnModeShow.setOnClickListener { selectIconMode(4) }

        cardIpInfo.setOnClickListener {
            val ipText = tvIp.text.toString().trim()
            if (ipText.isNotBlank() && !ipText.contains("正在") && !ipText.contains("未连接")) {
                copyToClipboard("WAN IP", ipText)
                Toast.makeText(this, "公网 IP 已复制到剪贴板", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startMonitorService() {
        checkAndRequestNotificationPermission()
        val intent = Intent(this, NetworkMonitorService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            NetworkMonitorService.isServiceRunning = true
            updateServiceButtonState()
            Toast.makeText(this, "监控服务已启动", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "服务启动失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopMonitorService() {
        val stopIntent = Intent(this, NetworkMonitorService::class.java).apply {
            action = NetworkMonitorService.ACTION_STOP_SERVICE
        }
        startService(stopIntent)
        stopService(Intent(this, NetworkMonitorService::class.java))
        NetworkMonitorService.isServiceRunning = false
        updateServiceButtonState()
        Toast.makeText(this, "监控服务已停止", Toast.LENGTH_SHORT).show()
    }

    private fun updateServiceButtonState() {
        val isRunning = NetworkMonitorService.isServiceRunning
        if (isRunning) {
            tvServiceControlTip.text = "状态栏常驻通知与实时测速服务正在运行"
            btnControlStart.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2563EB"))
            btnControlStart.setTextColor(Color.WHITE)
            btnControlStop.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            btnControlStop.setTextColor(Color.parseColor("#475569"))
        } else {
            tvServiceControlTip.text = "监控服务已停止，点击【启动】开启状态栏常驻监测"
            btnControlStart.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            btnControlStart.setTextColor(Color.parseColor("#475569"))
            btnControlStop.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#64748B"))
            btnControlStop.setTextColor(Color.WHITE)
        }
        btnControlRefresh.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        btnControlRefresh.setTextColor(Color.parseColor("#475569"))
    }

    private fun selectRouteMode(mode: Int) {
        window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        prefs.edit().putInt("route_mode", mode).apply()
        updateRouteModeSelection()

        val modeNames = listOf("智能自动分流", "海外 VPS 代理模式", "国内直连专属模式")
        Toast.makeText(this, "已切换为：${modeNames.getOrElse(mode) { "自动" }}", Toast.LENGTH_SHORT).show()

        NetworkMonitorService.requestManualRefresh(this)
    }

    private fun updateRouteModeSelection() {
        val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val currentMode = prefs.getInt("route_mode", IpFetcher.MODE_AUTO)
        val buttons = listOf(btnRouteAuto, btnRouteVps, btnRouteDomestic)
        buttons.forEachIndexed { index, button ->
            val isSelected = (index == currentMode)
            button.backgroundTintList = ColorStateList.valueOf(
                if (isSelected) Color.parseColor("#2563EB") else Color.TRANSPARENT
            )
            button.setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#475569"))
        }
    }

    private fun selectIconMode(mode: Int) {
        window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        prefs.edit().putInt("icon_mode", mode).apply()
        updateIconModeSelection()

        val modeNames = listOf("字母简码", "国旗 Emoji", "九宫格色块", "数字延迟", "展示模式 (5秒轮流)")
        Toast.makeText(this, "状态栏已切换为：${modeNames.getOrElse(mode) { "默认模式" }}", Toast.LENGTH_SHORT).show()

        if (NetworkMonitorService.isServiceRunning) {
            val intent = Intent(this, NetworkMonitorService::class.java).apply {
                action = NetworkMonitorService.ACTION_REFRESH_ICON
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun updateIconModeSelection() {
        val prefs = getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val currentMode = prefs.getInt("icon_mode", 0)
        val buttons = listOf(btnModeText, btnModeFlag, btnModeGrid, btnModeNumber, btnModeShow)
        buttons.forEachIndexed { index, button ->
            val isSelected = (index == currentMode)
            button.backgroundTintList = ColorStateList.valueOf(
                if (isSelected) Color.parseColor("#2563EB") else Color.TRANSPARENT
            )
            button.setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#475569"))
        }

        tvModeTip.text = when (currentMode) {
            0 -> "状态栏字母模式：显示2位国家/地区代码缩写（如 US / JP / CN）"
            1 -> "状态栏国旗模式：生动呈现节点所在国家/地区小国旗"
            2 -> "状态栏色块模式：3×3 矩阵动态呈现网络质量"
            3 -> "状态栏数字模式：双字符延迟大字显示（100ms以内/A为浅绿，B浅蓝，C浅粉，D浅红）"
            4 -> "状态栏展示模式：国外网络下每5秒轮流展示字母、国旗、色块、数字；国内固定显示中国国旗"
            else -> "状态栏展示模式：国外网络下每5秒轮流展示"
        }
    }

    private fun displayModel(model: NetworkDisplayModel) {
        val statusText = if (NetworkMonitorService.isServiceRunning) "● 实时监控中" else "○ 监控已停止"
        val countryEnWithAbbr = "${model.countryEn} (${model.locationEn.substringAfterLast(", ").trim()})"
        adjustRow1Badges(statusText, model.continent, model.countryZh, countryEnWithAbbr, model.flagEmoji)

        adjustRow2IpMetric(model)
        renderRow3LocationAndIsp(model)
        refreshLocalNetworkDisplay(model)
    }

    private fun adjustRow1Badges(
        statusText: String,
        continentText: String,
        countryZhText: String,
        countryEnText: String,
        flagEmoji: String
    ) {
        val isRunning = NetworkMonitorService.isServiceRunning
        tvServiceStatusBadge.text = statusText
        if (isRunning) {
            tvServiceStatusBadge.setTextColor(Color.parseColor("#16A34A"))
            tvServiceStatusBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
        } else {
            tvServiceStatusBadge.setTextColor(Color.parseColor("#64748B"))
            tvServiceStatusBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
        }

        tvContinentBadge.text = continentText
        tvCountryZhBadge.text = countryZhText
        tvCountryEnBadge.text = countryEnText
        tvCountryFlag.text = flagEmoji

        val totalLen = (statusText.length + countryZhText.length) * 1.8f +
                (continentText.length + countryEnText.length) * 0.95f

        val (textSizeSp, padH) = when {
            totalLen <= 38f -> Pair(11.0f, 6)
            totalLen <= 52f -> Pair(10.0f, 5)
            totalLen <= 65f -> Pair(8.8f, 4)
            totalLen <= 80f -> Pair(7.8f, 3)
            else -> Pair(7.0f, 2)
        }

        val density = resources.displayMetrics.density
        val padPxH = (padH * density).toInt()
        val padPxV = (2.5f * density).toInt()

        listOf(tvServiceStatusBadge, tvContinentBadge, tvCountryZhBadge, tvCountryEnBadge).forEach { badge ->
            badge.textSize = textSizeSp
            badge.setPadding(padPxH, padPxV, padPxH, padPxV)
        }
    }

    private fun adjustRow2IpMetric(model: NetworkDisplayModel) {
        tvIp.text = model.ip
        tvProtocolBadge.text = model.ipVersion

        val isIpv6 = model.ipVersion == "IPv6"

        val lpIp = tvIp.layoutParams as LinearLayout.LayoutParams
        val lpProto = tvProtocolBadge.layoutParams as LinearLayout.LayoutParams
        val lpLatency = tvLatencyBadge.layoutParams as LinearLayout.LayoutParams

        if (isIpv6) {
            lpIp.weight = 2.1f
            lpProto.weight = 0.65f
            lpLatency.weight = 1.15f

            tvIp.textSize = when {
                model.ip.length > 32 -> 9.5f
                model.ip.length > 24 -> 10.5f
                else -> 11.5f
            }
        } else {
            lpIp.weight = 1.6f
            lpProto.weight = 0.7f
            lpLatency.weight = 1.2f
            tvIp.textSize = 14.0f
        }

        tvIp.layoutParams = lpIp
        tvProtocolBadge.layoutParams = lpProto
        tvLatencyBadge.layoutParams = lpLatency

        if (model.isDomestic) {
            tvLatencyBadge.text = "国内直连"
            tvLatencyBadge.setTextColor(Color.parseColor("#15803D"))
            tvLatencyBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
        } else if (model.latencyMs >= 0) {
            tvLatencyBadge.text = "${model.latencyMs}ms · ${model.qualityText}"
            val (textColor, bgColor) = when {
                model.latencyMs <= 60 -> Pair(Color.parseColor("#15803D"), Color.parseColor("#DCFCE7"))
                model.latencyMs <= 120 -> Pair(Color.parseColor("#1D4ED8"), Color.parseColor("#DBEAFE"))
                model.latencyMs <= 200 -> Pair(Color.parseColor("#C2410C"), Color.parseColor("#FFEDD5"))
                else -> Pair(Color.parseColor("#B91C1C"), Color.parseColor("#FEE2E2"))
            }
            tvLatencyBadge.setTextColor(textColor)
            tvLatencyBadge.backgroundTintList = ColorStateList.valueOf(bgColor)
        } else {
            tvLatencyBadge.text = "-- ms · 检测中"
            tvLatencyBadge.setTextColor(Color.parseColor("#64748B"))
            tvLatencyBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
        }
    }

    private fun renderRow3LocationAndIsp(model: NetworkDisplayModel) {
        val zhPart = model.locationZh
        val enPart = model.locationEn
        val ispPart = model.ispName

        val candidateWithIsp = "$zhPart, $enPart · $ispPart"
        val candidateWithoutIsp = "$zhPart, $enPart"

        tvLocationAndIsp.post {
            val availableWidth = (tvLocationAndIsp.width - tvLocationAndIsp.paddingLeft - tvLocationAndIsp.paddingRight).toFloat()
            val paint = tvLocationAndIsp.paint

            val textToSet = if (availableWidth > 0) {
                if (paint.measureText(candidateWithIsp) <= availableWidth) {
                    candidateWithIsp
                } else {
                    candidateWithoutIsp
                }
            } else {
                val approxWidth = resources.displayMetrics.widthPixels - (16 * 2 + 18 * 2) * resources.displayMetrics.density
                if (paint.measureText(candidateWithIsp) <= approxWidth) candidateWithIsp else candidateWithoutIsp
            }

            tvLocationAndIsp.text = textToSet
        }
    }

    private fun refreshLocalNetworkDisplay(model: NetworkDisplayModel) {
        val localIp = getLocalIpAddress()
        val netType = getNetworkTypeName(this)
        tvLocalNetworkInfo.text = "局域网: $localIp · $netType"

        val gw = getDefaultGateway(this)
        tvGateway.text = if (gw.isNotBlank()) "网关: $gw" else "链路: 活跃"
        tvGatewayAndSource.text = model.apiSource.ifBlank { "智能探测" }
    }

    private fun getLocalIpAddress(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val host = addr.hostAddress ?: ""
                        if (!host.startsWith("127.") && !host.startsWith("10.0.2.")) {
                            return host
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return "127.0.0.1"
    }

    private fun getNetworkTypeName(context: Context): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return "未联网"
        val caps = cm.getNetworkCapabilities(network) ?: return "未知网络"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN / 代理链路"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi 无线网络"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动蜂窝 (5G/4G)"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网"
            else -> "已连接网络"
        }
    }

    private fun getDefaultGateway(context: Context): String {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val activeNetwork = cm.activeNetwork ?: return ""
            val linkProperties = cm.getLinkProperties(activeNetwork) ?: return ""
            for (route in linkProperties.routes) {
                if (route.isDefaultRoute && route.gateway != null) {
                    val gw = route.gateway?.hostAddress
                    if (!gw.isNullOrBlank() && gw != "0.0.0.0") {
                        return gw
                    }
                }
            }
        } catch (_: Exception) {}
        return ""
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, text)
        clipboard.setPrimaryClip(clip)
        window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }
}
