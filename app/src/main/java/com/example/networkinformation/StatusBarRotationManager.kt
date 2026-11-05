package com.example.networkinformation

import android.content.Context
import android.util.Log

/**
 * 历史轮播管理器兼容性空实现 (StatusBarRotationManager)
 *
 * 【架构重构说明】：
 * 旧版中该类独立运行 5 秒 Handler 循环，并在内部调用 NotificationManager.notify(1001, ...)，
 * 导致与全局核心单例服务 NetworkMonitorService 争抢同一个通知 ID (1001)，
 * 并在特定时间点覆盖状态栏图标，导致长方形 Emoji 国旗和错误地址重新出现。
 *
 * 现已将全部状态栏与通知栏调度逻辑 100% 收敛至 NetworkMonitorService (SSOT)，
 * 本类仅作为无害的兼容占位符，彻底切断所有冲突通知发送与多余后台计时器。
 */
object StatusBarRotationManager {
    private const val TAG = "StatusBarRotator"

    fun start(context: Context, resetToStart: Boolean = true) {
        Log.d(TAG, "已统一收敛至 NetworkMonitorService 主调度器，无需独立轮询")
    }

    fun stop() {
        // no-op
    }

    fun pause() {
        // no-op
    }

    fun resume(context: Context) {
        // no-op
    }

    fun getCurrentStep(): Int = 0

    fun updateNotificationWithStep(context: Context, step: Int) {
        // no-op: 由 NetworkMonitorService 统一定时调度
    }
}
