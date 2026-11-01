package com.example.networkinformation

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews
import android.widget.Toast

/**
 * 桌面小组件 1：极简透明款 (4x2 / 4x1)
 */
class NetworkWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_REFRESH) {
            Toast.makeText(context, "正在刷新网络信息...", Toast.LENGTH_SHORT).show()
            IpFetcher.clearCache()
            NetworkMonitorService.requestManualRefresh(context)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val model = NetworkMonitorService.currentDisplayModel ?: NetworkDisplayModel.createPlaceholder()
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, buildTransparentViews(context, model))
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        val model = NetworkMonitorService.currentDisplayModel ?: NetworkDisplayModel.createPlaceholder()
        updateAllWidgets(context, model)
    }

    companion object {
        const val ACTION_WIDGET_REFRESH = "com.example.networkinformation.WIDGET_REFRESH"

        fun updateAllWidgets(context: Context, model: NetworkDisplayModel) {
            try {
                val appWidgetManager = AppWidgetManager.getInstance(context) ?: return

                // 1. 刷新极简透明款
                val comp1 = ComponentName(context, NetworkWidgetProvider::class.java)
                val ids1 = appWidgetManager.getAppWidgetIds(comp1)
                if (ids1 != null && ids1.isNotEmpty()) {
                    for (id in ids1) {
                        appWidgetManager.updateAppWidget(id, buildTransparentViews(context, model))
                    }
                }

                // 2. 刷新灵动胶囊款
                val comp2 = ComponentName(context, NetworkCapsuleWidgetProvider::class.java)
                val ids2 = appWidgetManager.getAppWidgetIds(comp2)
                if (ids2 != null && ids2.isNotEmpty()) {
                    for (id in ids2) {
                        appWidgetManager.updateAppWidget(id, buildCapsuleViews(context, model))
                    }
                }

                // 3. 刷新状态卡片款
                val comp3 = ComponentName(context, NetworkWeatherWidgetProvider::class.java)
                val ids3 = appWidgetManager.getAppWidgetIds(comp3)
                if (ids3 != null && ids3.isNotEmpty()) {
                    for (id in ids3) {
                        appWidgetManager.updateAppWidget(id, buildWeatherViews(context, model))
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        fun updateAllWidgets(context: Context, info: IpInfo?, rttMs: Long = -1L) {
            val targetInfo = info ?: IpInfo("正在检测...", "CN", "中国", "", "", "", "", "")
            val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
            val routeMode = prefs.getInt("route_mode", IpFetcher.MODE_AUTO)
            val model = NetworkFormatter.buildDisplayModel(targetInfo, rttMs, routeMode)
            updateAllWidgets(context, model)
        }

        fun buildTransparentViews(context: Context, model: NetworkDisplayModel): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_network_4x2)
            val ipDisplay = if (model.ipVersion == "IPv6") "IPv6" else model.ip.ifBlank { "未连接" }
            views.setTextViewText(R.id.tvWidgetIp, ipDisplay)
            views.setTextViewText(R.id.tvWidgetFlag, model.flagEmoji)

            val pureLatency = if (model.latencyMs >= 0) "${model.latencyMs}" else "--"
            views.setTextViewText(R.id.tvWidgetLocationEn, model.locationEn)

            val ispWithLatency = if (model.latencyMs >= 0) "${model.ispName} ·$pureLatency" else model.ispName
            views.setTextViewText(R.id.tvWidgetIsp, ispWithLatency)

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val refreshIntent = Intent(context, NetworkWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_REFRESH
            }
            val refreshPendingIntent = PendingIntent.getBroadcast(context, 2002, refreshIntent, flags)
            views.setOnClickPendingIntent(R.id.widget_root, refreshPendingIntent)
            views.setOnClickPendingIntent(R.id.tvWidgetIp, refreshPendingIntent)
            views.setOnClickPendingIntent(R.id.tvWidgetLocationEn, refreshPendingIntent)
            views.setOnClickPendingIntent(R.id.tvWidgetIsp, refreshPendingIntent)

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openAppPendingIntent = PendingIntent.getActivity(context, 2001, openAppIntent, flags)
            views.setOnClickPendingIntent(R.id.tvWidgetFlag, openAppPendingIntent)

            return views
        }

        fun buildCapsuleViews(context: Context, model: NetworkDisplayModel): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_network_capsule)
            val ipDisplay = if (model.ipVersion == "IPv6") "IPv6" else model.ip.ifBlank { "未连接" }
            val pureLatency = if (model.latencyMs >= 0) "${model.latencyMs}" else "--"

            views.setTextViewText(R.id.tvCapsuleFlag, model.flagEmoji)
            views.setTextViewText(R.id.tvCapsuleIp, ipDisplay)
            views.setTextViewText(R.id.tvCapsuleLatency, pureLatency) // 纯数字无 ms
            views.setTextViewText(R.id.tvCapsuleLocation, model.locationEn)
            views.setTextViewText(R.id.tvCapsuleIsp, model.ispName)

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val refreshIntent = Intent(context, NetworkCapsuleWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_REFRESH
            }
            val refreshPendingIntent = PendingIntent.getBroadcast(context, 2003, refreshIntent, flags)
            views.setOnClickPendingIntent(R.id.widget_capsule_root, refreshPendingIntent)
            views.setOnClickPendingIntent(R.id.tvCapsuleIp, refreshPendingIntent)
            views.setOnClickPendingIntent(R.id.tvCapsuleLocation, refreshPendingIntent)
            views.setOnClickPendingIntent(R.id.tvCapsuleIsp, refreshPendingIntent)

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openAppPendingIntent = PendingIntent.getActivity(context, 2001, openAppIntent, flags)
            views.setOnClickPendingIntent(R.id.btnWidgetCapsuleAction, openAppPendingIntent)

            return views
        }

        fun buildWeatherViews(context: Context, model: NetworkDisplayModel): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_network_weather)
            val ipDisplay = if (model.ipVersion == "IPv6") "IPv6" else model.ip.ifBlank { "未连接" }
            val pureLatency = if (model.latencyMs >= 0) "${model.latencyMs}" else "--"

            views.setTextViewText(R.id.tvWeatherFlag, model.flagEmoji)
            views.setTextViewText(R.id.tvWeatherLocation, model.locationEn)
            views.setTextViewText(R.id.tvWeatherLatency, pureLatency) // 纯数字无 ms
            views.setTextViewText(R.id.tvWeatherIp, ipDisplay)
            views.setTextViewText(R.id.tvWeatherIsp, model.ispName)

            // 动态安全解析可选子控件，彻底杜绝 tvWeatherRoute / tvWeatherProtocol 找不到 ID 引起的编译报错
            try {
                val protocolId = context.resources.getIdentifier("tvWeatherProtocol", "id", context.packageName)
                if (protocolId != 0) {
                    views.setTextViewText(protocolId, "${model.ipVersion} ·${if (model.isDomestic) "国内" else "公网"}")
                }
                val qualityId = context.resources.getIdentifier("tvWeatherQuality", "id", context.packageName)
                if (qualityId != 0) {
                    views.setTextViewText(qualityId, "● ${model.qualityText}")
                }
                val routeId = context.resources.getIdentifier("tvWeatherRoute", "id", context.packageName)
                if (routeId != 0) {
                    views.setTextViewText(routeId, if (model.isDomestic) "直连网络" else "代理节点")
                }
            } catch (_: Exception) {}

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val refreshIntent = Intent(context, NetworkWeatherWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_REFRESH
            }
            val refreshPendingIntent = PendingIntent.getBroadcast(context, 2004, refreshIntent, flags)
            views.setOnClickPendingIntent(R.id.widget_weather_root, refreshPendingIntent)

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openAppPendingIntent = PendingIntent.getActivity(context, 2001, openAppIntent, flags)
            views.setOnClickPendingIntent(R.id.tvWeatherFlag, openAppPendingIntent)

            return views
        }
    }
}

/**
 * 桌面小组件 2：灵动胶囊款 (4x1)
 */
class NetworkCapsuleWidgetProvider : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == NetworkWidgetProvider.ACTION_WIDGET_REFRESH) {
            Toast.makeText(context, "正在刷新网络信息...", Toast.LENGTH_SHORT).show()
            IpFetcher.clearCache()
            NetworkMonitorService.requestManualRefresh(context)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val model = NetworkMonitorService.currentDisplayModel ?: NetworkDisplayModel.createPlaceholder()
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, NetworkWidgetProvider.buildCapsuleViews(context, model))
        }
    }
}

/**
 * 桌面小组件 3：状态卡片款 (4x2)
 */
class NetworkWeatherWidgetProvider : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == NetworkWidgetProvider.ACTION_WIDGET_REFRESH) {
            Toast.makeText(context, "正在刷新网络信息...", Toast.LENGTH_SHORT).show()
            IpFetcher.clearCache()
            NetworkMonitorService.requestManualRefresh(context)
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val model = NetworkMonitorService.currentDisplayModel ?: NetworkDisplayModel.createPlaceholder()
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, NetworkWidgetProvider.buildWeatherViews(context, model))
        }
    }
}
