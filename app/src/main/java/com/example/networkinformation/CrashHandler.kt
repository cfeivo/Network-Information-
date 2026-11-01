package com.example.networkinformation

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CrashHandler private constructor(private val context: Context) : Thread.UncaughtExceptionHandler {

    private val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()

    init {
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    companion object {
        @Volatile
        private var instance: CrashHandler? = null

        fun init(context: Context) {
            if (instance == null) {
                synchronized(CrashHandler::class.java) {
                    if (instance == null) {
                        instance = CrashHandler(context.applicationContext)
                    }
                }
            }
        }
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            saveCrashLog(thread, throwable)
        } catch (e: Exception) {
            Log.e("CrashHandler", "Failed to process crash log", e)
        } finally {
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun saveCrashLog(thread: Thread, throwable: Throwable) {
        val timeFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val timestamp = timeFormatter.format(Date())

        val stringWriter = StringWriter()
        throwable.printStackTrace(PrintWriter(stringWriter))

        val logContent = """
            ========= CRASH REPORT =========
            Time: $timestamp
            Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})
            Thread: ${thread.name}
            Exception: ${throwable.javaClass.name}
            Message: ${throwable.message}
            Stack Trace:
            $stringWriter
            =================================
        """.trimIndent()

        try {
            // 优先存储在外部文件目录，若不可用则自动回退至内部存储目录，避免空指针崩溃
            val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
            val logDir = File(baseDir, "crash_logs")
            if (!logDir.exists()) logDir.mkdirs()

            val logFile = File(logDir, "crash_latest.log")
            FileWriter(logFile, false).use { it.write(logContent) }

            Log.e("CrashHandler", "Crash saved to: ${logFile.absolutePath}")
        } catch (e: Exception) {
            Log.e("CrashHandler", "Save crash log failed", e)
        }
    }
}
