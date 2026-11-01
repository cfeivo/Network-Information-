package com.example.networkinformation

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.RemoteViews

/**
 * 专职状态栏小图标轮换管理器
 * 独立接管“展示模式”下的 5 秒自动轮换：
 * - 国外网络下：按 字母(0) -> 国旗(1) -> 色块(2) -> 数字(3) 每 5 秒自动轮替；
 * - 国内网络下：固定只显示中国国旗 🇨🇳；
 * - 基于主线程 MainLooper 递归定时调度，应用程序最小化后绝不停滞。
 */
object StatusBarRotationManager {

    private const val TAG = "StatusBarRotator"
    private const val NOTIFICATION_ID = 1001
    private const val CHANNEL_ID = "network_info_channel_v3"
    private const val ROTATION_INTERVAL_MS = 5000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isRunning = false
    private var currentStep = 0
    private var appContext: Context? = null

    private val rotationTask = object : Runnable {
        override fun run() {
            try {
                val ctx = appContext
                if (ctx != null && isRunning) {
                    val prefs = ctx.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
                    val iconMode = prefs.getInt("icon_mode", 0)

                    if (iconMode == 4 && NetworkMonitorService.isServiceRunning) {
                        currentStep = (currentStep + 1) % 4
                        updateNotificationWithStep(ctx, currentStep)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "状态栏轮询发生异常", e)
            } finally {
                val ctx = appContext
                val prefs = ctx?.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
                val iconMode = prefs?.getInt("icon_mode", 0) ?: 0

                // 只要展示模式与服务处于激活状态，必定持续 post 下一个 5000ms 周期
                if (isRunning && iconMode == 4 && NetworkMonitorService.isServiceRunning) {
                    mainHandler.postDelayed(this, ROTATION_INTERVAL_MS)
                } else {
                    isRunning = false
                }
            }
        }
    }

    fun start(context: Context, resetToStart: Boolean = true) {
        appContext = context.applicationContext
        val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        val iconMode = prefs.getInt("icon_mode", 0)

        if (iconMode != 4) {
            stop()
            return
        }

        if (resetToStart) {
            currentStep = 0
            mainHandler.removeCallbacks(rotationTask)
            isRunning = false
        }

        if (!isRunning) {
            isRunning = true
            mainHandler.removeCallbacks(rotationTask)
            mainHandler.postDelayed(rotationTask, ROTATION_INTERVAL_MS)
            updateNotificationWithStep(context, currentStep)
        }
    }

    fun stop() {
        isRunning = false
        mainHandler.removeCallbacks(rotationTask)
    }

    fun pause() {
        isRunning = false
        mainHandler.removeCallbacks(rotationTask)
    }

    fun resume(context: Context) {
        start(context, resetToStart = false)
    }

    fun getCurrentStep(): Int = currentStep

    fun updateNotificationWithStep(context: Context, step: Int) {
        try {
            val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
            val routeMode = prefs.getInt("route_mode", IpFetcher.MODE_AUTO)
            val info = NetworkMonitorService.currentIpInfo ?: IpInfo(
                ip = "正在检测...",
                countryCode = "NC",
                countryName = "正在连接",
                regionName = "",
                cityName = "",
                districtName = "",
                isp = "获取中...",
                apiSource = "System"
            )
            val rttMs = NetworkMonitorService.currentRttMs

            val isChinaDomestic = (info.countryCode.uppercase().trim() == "CN") ||
                    (routeMode == IpFetcher.MODE_DOMESTIC)

            // 图标渲染核心逻辑：国内直连展示中国国旗；国外网络按 step 循环轮替
            val icon: Icon = try {
                if (isChinaDomestic) {
                    IconHelper.getDynamicIcon(context, "CN", showFlag = true)
                } else {
                    when (step % 4) {
                        0 -> IconHelper.getDynamicIcon(context, info.countryCode, showFlag = false) // 字母
                        1 -> IconHelper.getDynamicIcon(context, info.countryCode, showFlag = true)  // 国旗
                        2 -> IconHelper.createPingQualityGridIcon(rttMs)                             // 色块
                        3 -> IconHelper.createLatencyNumberIcon(rttMs)                              // 数字
                        else -> IconHelper.getDynamicIcon(context, info.countryCode, showFlag = false)
                    }
                }
            } catch (e: Exception) {
                Icon.createWithResource(context, R.mipmap.ic_launcher)
            }

            val ipVersion = info.getIpVersion()
            val rawAddress = info.getChineseAddress()
            val chineseAddr = if (rawAddress.isBlank() || rawAddress == "未知") "中国" else rawAddress
            val ispStr = info.getChineseIsp()

            val line1Content = if (isChinaDomestic) {
                "IP：${info.ip} (中华人民共和国, CN) [$ipVersion]"
            } else {
                val countryCodeFormatted = info.countryCode.uppercase().ifBlank { "NC" }
                val chineseCountryName = info.getChineseCountry().ifBlank { "网络节点" }
                "IP：${info.ip} ($chineseCountryName, $countryCodeFormatted) [$ipVersion]"
            }

            val line2Content = if (isChinaDomestic) {
                "归属地：$chineseAddr  运营商：$ispStr"
            } else {
                val pingText = if (rttMs >= 0) "${rttMs}ms" else "检测中..."
                val qualityEn = when {
                    rttMs < 0 -> "CONNECTING"
                    rttMs <= 60 -> "EXCELLENT"
                    rttMs <= 120 -> "GOOD"
                    rttMs <= 200 -> "FAIR"
                    else -> "SLOW"
                }
                "延迟：$pingText  状态：$qualityEn  节点：$ispStr"
            }

            val maxLen = maxOf(line1Content.length, line2Content.length)
            val calculatedSp = when {
                maxLen <= 22 -> 16.5f
                maxLen <= 30 -> 14.5f
                maxLen <= 38 -> 13.0f
                else -> 11.5f
            }

            val refreshIntent = Intent(context, NetworkMonitorService::class.java).apply {
                action = NetworkMonitorService.ACTION_MANUAL_REFRESH
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val refreshPendingIntent = PendingIntent.getService(context, 1002, refreshIntent, flags)

            val remoteViews = RemoteViews(context.packageName, R.layout.notification_custom).apply {
                setTextViewText(R.id.tv_line1, line1Content)
                setTextViewText(R.id.tv_line2, line2Content)
                setTextViewTextSize(R.id.tv_line1, android.util.TypedValue.COMPLEX_UNIT_SP, calculatedSp)
                setTextViewTextSize(R.id.tv_line2, android.util.TypedValue.COMPLEX_UNIT_SP, calculatedSp)
                setOnClickPendingIntent(android.R.id.background, refreshPendingIntent)
            }

            val bigTextContent = if (isChinaDomestic) {
                "归属地: $chineseAddr\n网络模式: 国内直连 (延迟测试已关闭)\n运营商: $ispStr\n数据来源: ${info.apiSource}"
            } else {
                val pingText = if (rttMs >= 0) "${rttMs}ms" else "检测中..."
                val qualityEn = when {
                    rttMs < 0 -> "CONNECTING"
                    rttMs <= 60 -> "EXCELLENT"
                    rttMs <= 120 -> "GOOD"
                    rttMs <= 200 -> "FAIR"
                    else -> "SLOW"
                }
                "归属地: $chineseAddr\n延迟: $pingText ($qualityEn)\n节点/运营商: $ispStr\n数据来源: ${info.apiSource}"
            }

            val bigTextStyle = Notification.BigTextStyle()
                .setBigContentTitle("IP: ${info.ip} [$ipVersion]")
                .bigText(bigTextContent)

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }

            builder.apply {
                setSmallIcon(icon)
                setCustomContentView(remoteViews)
                setCustomBigContentView(remoteViews)
                setStyle(bigTextStyle)
                setOngoing(true)
                setOnlyAlertOnce(true)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                }
            }

            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIFICATION_ID, builder.build())
        } catch (e: Exception) {
            Log.e(TAG, "更新状态栏通知失败", e)
        }
    }
}
