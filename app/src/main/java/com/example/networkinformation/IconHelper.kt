package com.example.networkinformation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Icon
import java.util.Locale
import kotlin.math.abs

/**
 * 状态栏与通知栏高品质图标绘制核心 (IconHelper)
 * - 4 种轮播图标统一规范 (Pixel-Perfect Alignment & 最大化视口)：
 *   1. 统一 192x192 画布 (`CANVAS_SIZE = 192`)
 *   2. 【就大不就小，消除多余内边距】：`ICON_MARGIN = 2f`，可用内容区达 `RectF(2f, 2f, 190f, 190f)` (188x188 满画幅视口)
 *   3. 统一外框圆角 `radius = 32f`
 *   4. 【数字与字母同步大幅放大】：字号同步提升至 148f / 140f，字重使用 sans-serif-black，饱满顶满画幅！
 *   5. 【底色全面升级为淡色系】：数字模式 (A浅绿，B浅蓝，C浅粉，D浅红) 与字母简码均采用柔和淡色底 + 高对比同色系深色大字！
 *   6. 【100% 严格调用 square-flags 本地缓存】：绝不用长方形系统 Emoji，绝不手动画国旗！
 */
object IconHelper {

    const val CANVAS_SIZE = 192 // 192x192 Retina 高清抗锯齿画布
    const val ICON_MARGIN = 2f // 消除内缩，就大不就小，全画幅绘制
    const val CORNER_RADIUS = 32f

    /**
     * 获取统一的 188x188 满格视口边界矩形
     */
    fun getUnifiedBounds(): RectF = RectF(ICON_MARGIN, ICON_MARGIN, CANVAS_SIZE - ICON_MARGIN, CANVAS_SIZE - ICON_MARGIN)

    /**
     * 1. 状态栏正方形小国旗 (100% 严格调用 square-flags 本地缓存，贴合 188x188 统一满画幅)
     * - 规则：https://kapowaz.github.io/square-flags/flags/{xx}.svg
     * - 优先从本地缓存库 (context.filesDir/square_flags/) 中提取 0ms 渲染位图；
     * - 若未下载或下载失败：彻底移除系统长方形 Emoji，严格使用【双字母代码警告卡片】提出警示！
     */
    fun drawFlagOrTextIcon(emoji: String, countryCode: String, context: Context? = null): Bitmap {
        val bitmap = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val codeClean = countryCode.uppercase(Locale.ROOT).trim().ifBlank { "CN" }
        val rect = getUnifiedBounds()

        // 1. 优先检索 SquareFlagManager 本地下载缓存库 (0ms 极速装载 1:1 正方形国旗位图)
        val cachedBmp = if (context != null) {
            SquareFlagManager.getCachedSquareFlagBitmap(context, codeClean)
        } else null

        if (cachedBmp != null) {
            // 成功命中 square-flags 缓存：满画幅 188x188 正方形裁切并绘制
            val clipPath = Path().apply {
                addRoundRect(rect, CORNER_RADIUS, CORNER_RADIUS, Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(clipPath)
            val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(cachedBmp, null, rect, filterPaint)
            canvas.restore()

            // 统一微光细边框
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#334155")
                style = Paint.Style.STROKE
                strokeWidth = 2.0f
            }
            canvas.drawRoundRect(rect, CORNER_RADIUS, CORNER_RADIUS, strokePaint)
        } else {
            // 2. 本地暂无缓存或下载失败：在国旗位置严格以【双字母代码警告卡片】呈现（绝不用长方形 Emoji，绝不手动画国旗）
            if (context != null) {
                SquareFlagManager.triggerFlagDownload(context, codeClean)
            }
            drawWarningLetterCode(canvas, rect, codeClean)
        }

        return bitmap
    }

    /**
     * 国旗未就绪或下载失败时的字母代码警告卡片 (188x188 满画幅，警示金边框 + 两位国家代码)
     */
    private fun drawWarningLetterCode(canvas: Canvas, rect: RectF, code: String) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, CORNER_RADIUS, CORNER_RADIUS, bgPaint)

        val warnStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F59E0B")
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
        }
        canvas.drawRoundRect(rect, CORNER_RADIUS, CORNER_RADIUS, warnStroke)

        // 居中大号两位国家字母代码 (同步大幅放大至 132f)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            textSize = 132f
        }
        val fontMetrics = textPaint.fontMetrics
        val baseline = (CANVAS_SIZE / 2f) - ((fontMetrics.ascent + fontMetrics.descent) / 2f)
        canvas.drawText(code.take(2).uppercase(Locale.ROOT), CANVAS_SIZE / 2f, baseline, textPaint)

        val warnDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F59E0B")
            style = Paint.Style.FILL
        }
        val warnDotBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        val dotX = rect.right - 20f
        val dotY = rect.top + 20f
        canvas.drawCircle(dotX, dotY, 9f, warnDotBorder)
        canvas.drawCircle(dotX, dotY, 9f, warnDotPaint)
    }

    /**
     * 2. 状态栏纯数字延迟图标 (严格贴合 188x188 满画幅与圆角，数字同步大幅放大，底色升级为现有颜色的淡色系)
     */
    fun drawLatencyIcon(rttMs: Long): Bitmap {
        val bitmap = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val displayText = formatLatencyToTwoChars(rttMs)
        val (bgColor, textColor) = getLatencyTonalColors(displayText)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }

        val rect = getUnifiedBounds()
        canvas.drawRoundRect(rect, CORNER_RADIUS, CORNER_RADIUS, bgPaint)

        // 精致微光边缘细线，确保淡色在任何状态栏背景下轮廓分明
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
            alpha = 70
        }
        canvas.drawRoundRect(rect, CORNER_RADIUS, CORNER_RADIUS, strokePaint)

        // 【同步大幅放大数字】：字号提升至 148f，字重使用 sans-serif-black，饱满占据 188x188 视口
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            textSize = 148f
        }

        val maxSafeWidth = rect.width() - 8f // 左右收缩至极限，仅留 4f 边距
        val textWidth = textPaint.measureText(displayText)
        if (textWidth > maxSafeWidth) {
            textPaint.textSize = textPaint.textSize * (maxSafeWidth / textWidth)
        }

        val fontMetrics = textPaint.fontMetrics
        val baseline = (CANVAS_SIZE / 2f) - ((fontMetrics.ascent + fontMetrics.descent) / 2f)
        canvas.drawText(displayText, CANVAS_SIZE / 2f, baseline, textPaint)

        return bitmap
    }

    /**
     * 3. 状态栏两位标准字母代码图标 (严格贴合 188x188 满画幅与圆角，字母同步大幅放大，底色升级为现有颜色的淡色系)
     */
    fun drawTextIcon(countryCodeOrText: String, customBgColor: Int? = null): Bitmap {
        val bitmap = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val clean = countryCodeOrText.trim().uppercase(Locale.ROOT)
        val displayText = when {
            clean.length == 2 -> clean
            clean.contains("UNITED STATES") || clean.contains("USA") -> "US"
            clean.contains("JAPAN") -> "JP"
            clean.contains("CHINA") -> "CN"
            clean.contains("SINGAPORE") -> "SG"
            clean.contains("HONG KONG") -> "HK"
            clean.contains("TAIWAN") -> "TW"
            clean.contains("KOREA") -> "KR"
            clean.contains("GERMANY") -> "DE"
            clean.length > 2 -> clean.take(2)
            else -> clean.ifBlank { "--" }
        }

        val (defaultBgColor, defaultTextColor) = getCountryTonalColors(displayText)
        val bgColor = customBgColor ?: defaultBgColor
        val textColor = if (customBgColor != null) Color.WHITE else defaultTextColor

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }

        val rect = getUnifiedBounds()
        canvas.drawRoundRect(rect, CORNER_RADIUS, CORNER_RADIUS, bgPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
            alpha = 70
        }
        canvas.drawRoundRect(rect, CORNER_RADIUS, CORNER_RADIUS, strokePaint)

        // 【同步大幅放大字母】：字号提升至 140f，字重使用 sans-serif-black，饱满占据视口
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            textSize = 140f
        }

        val maxAllowedWidth = rect.width() - 8f
        val textWidth = textPaint.measureText(displayText)
        if (textWidth > maxAllowedWidth) {
            textPaint.textSize = textPaint.textSize * (maxAllowedWidth / textWidth)
        }

        val fontMetrics = textPaint.fontMetrics
        val baseline = (CANVAS_SIZE / 2f) - ((fontMetrics.ascent + fontMetrics.descent) / 2f)
        canvas.drawText(displayText, CANVAS_SIZE / 2f, baseline, textPaint)

        return bitmap
    }

    /**
     * 4. 状态栏 3x3 纯延迟色块矩阵九宫格 (满格画幅尺寸: 188x188，就大不就小，与系统原生图标等大)
     */
    fun drawPingQualityGridIcon(rttMs: Long, lossRate: Float = 0f): Bitmap {
        val bitmap = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val gridColors = calculateLatencyGridColors(rttMs)
        draw3x3Grid(canvas, gridColors)

        return bitmap
    }

    private fun draw3x3Grid(canvas: Canvas, gridColors: Array<Int>) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val padding = ICON_MARGIN // 2f
        val spacing = 5f
        val cellSize = (CANVAS_SIZE - padding * 2 - spacing * 2) / 3f // 59.33f
        val cellRadius = 10f

        for (row in 0 until 3) {
            for (col in 0 until 3) {
                bgPaint.color = gridColors[row * 3 + col]
                val left = padding + col * (cellSize + spacing)
                val top = padding + row * (cellSize + spacing)
                canvas.drawRoundRect(RectF(left, top, left + cellSize, top + cellSize), cellRadius, cellRadius, bgPaint)
            }
        }
    }

    fun createPingQualityGridIcon(rttMs: Long, lossRate: Float = 0f): Icon {
        return Icon.createWithBitmap(drawPingQualityGridIcon(rttMs, lossRate))
    }

    fun createLatencyNumberIcon(rttMs: Long): Icon {
        return Icon.createWithBitmap(drawLatencyIcon(rttMs))
    }

    fun createMaxSquareTextIcon(codeTwoChars: String): Icon {
        return Icon.createWithBitmap(drawTextIcon(codeTwoChars))
    }

    fun getDynamicIcon(context: Context, countryCode: String, showFlag: Boolean): Icon {
        val isDomestic = countryCode.uppercase(Locale.ROOT).trim() == "CN"
        val bitmap = if (isDomestic) {
            drawFlagOrTextIcon("", "CN", context)
        } else {
            drawFlagOrTextIcon(
                if (showFlag) NetworkFormatter.countryCodeToEmoji(countryCode) else "",
                countryCode,
                context
            )
        }
        return Icon.createWithBitmap(bitmap)
    }

    private fun calculateLatencyGridColors(rttMs: Long): Array<Int> {
        val colorGreen = Color.parseColor("#10B981")
        val colorYellow = Color.parseColor("#F59E0B")
        val colorRed = Color.parseColor("#F43F5E")

        val gridColors = Array(9) { colorGreen }

        when {
            rttMs < 0 || rttMs > 250 -> {
                for (i in 0 until 9) gridColors[i] = colorRed
            }
            rttMs <= 90 -> {
                for (i in 0 until 9) gridColors[i] = colorGreen
            }
            else -> {
                val yellowCount = ((rttMs - 90) * 9 / 160).toInt().coerceIn(1, 9)
                for (i in 0 until 9) {
                    gridColors[i] = if (i < yellowCount) colorYellow else colorGreen
                }
            }
        }
        return gridColors
    }

    fun formatLatencyToTwoChars(rttMs: Long): String {
        return when {
            rttMs < 0 -> "--"
            rttMs < 100 -> rttMs.toString()
            rttMs < 1000 -> {
                val roundedToTen = ((rttMs + 5) / 10).toInt()
                val hundreds = roundedToTen / 10
                val tens = roundedToTen % 10
                when {
                    hundreds in 1..9 -> {
                        val letter = ('A' + (hundreds - 1))
                        "$letter$tens"
                    }
                    hundreds >= 10 -> "1K"
                    else -> "${tens * 10}"
                }
            }
            rttMs < 10000 -> "${(rttMs + 500) / 1000}K"
            else -> "9K"
        }
    }

    /**
     * 数字延迟模式淡色搭配引擎 (A浅绿，B浅蓝，C浅粉，D浅红)
     * 返回：Pair(淡色底色, 同色系高对比深色大字)
     */
    fun getLatencyTonalColors(displayText: String): Pair<Int, Int> {
        if (displayText == "--") {
            return Pair(Color.parseColor("#E2E8F0"), Color.parseColor("#334155")) // 浅灰底 + 深灰字
        }

        if (displayText.endsWith("K")) {
            return Pair(Color.parseColor("#FECDD3"), Color.parseColor("#881337")) // 浅红底 + 深红字
        }

        val firstChar = displayText.firstOrNull() ?: return Pair(Color.parseColor("#E2E8F0"), Color.parseColor("#334155"))

        return when {
            displayText.all { it.isDigit() } || firstChar == 'A' -> {
                // A / <100ms：浅绿底 + 深绿大字
                Pair(Color.parseColor("#A7F3D0"), Color.parseColor("#065F46"))
            }
            firstChar == 'B' -> {
                // B / 100~199ms：浅蓝底 + 深蓝大字
                Pair(Color.parseColor("#BAE6FD"), Color.parseColor("#075985"))
            }
            firstChar == 'C' -> {
                // C / 200~299ms：浅粉底 + 深洋红大字
                Pair(Color.parseColor("#FBCFE8"), Color.parseColor("#831843"))
            }
            firstChar == 'D' || (firstChar in 'E'..'Z') -> {
                // D / >=300ms：浅红底 + 深红大字
                Pair(Color.parseColor("#FECDD3"), Color.parseColor("#881337"))
            }
            else -> Pair(Color.parseColor("#FECDD3"), Color.parseColor("#881337"))
        }
    }

    fun getLatencyBgColorByLetter(displayText: String): Int {
        return getLatencyTonalColors(displayText).first
    }

    /**
     * 字母代码模式淡色搭配引擎
     * 返回：Pair(淡色底色, 同色系高对比深色大字)
     */
    fun getCountryTonalColors(code: String): Pair<Int, Int> {
        return when (code.uppercase(Locale.ROOT)) {
            "CN" -> Pair(Color.parseColor("#FECDD3"), Color.parseColor("#881337")) // 浅红/粉
            "JP" -> Pair(Color.parseColor("#FCE7F3"), Color.parseColor("#831843")) // 浅樱粉
            "SG" -> Pair(Color.parseColor("#A7F3D0"), Color.parseColor("#065F46")) // 浅绿
            "HK" -> Pair(Color.parseColor("#FEF3C7"), Color.parseColor("#78350F")) // 浅琥珀金
            "KR" -> Pair(Color.parseColor("#FFEDD5"), Color.parseColor("#7C2D12")) // 浅暖橙
            "US" -> Pair(Color.parseColor("#E0E7FF"), Color.parseColor("#312E81")) // 浅靛蓝
            "MO" -> Pair(Color.parseColor("#CCFBF1"), Color.parseColor("#115E59")) // 浅青
            "TW" -> Pair(Color.parseColor("#CFFAFE"), Color.parseColor("#155E75")) // 浅天蓝
            "DE" -> Pair(Color.parseColor("#E2E8F0"), Color.parseColor("#1E293B")) // 浅石板灰
            "移动" -> Pair(Color.parseColor("#BAE6FD"), Color.parseColor("#075985")) // 浅天蓝
            "电信" -> Pair(Color.parseColor("#DBEAFE"), Color.parseColor("#1E40AF")) // 浅宝蓝
            "联通" -> Pair(Color.parseColor("#FFEDD5"), Color.parseColor("#9A3412")) // 浅暖橙
            "广电" -> Pair(Color.parseColor("#CCFBF1"), Color.parseColor("#115E59")) // 浅青
            "V4", "IPV4" -> Pair(Color.parseColor("#E2E8F0"), Color.parseColor("#334155"))
            "V6", "IPV6" -> Pair(Color.parseColor("#EDE9FE"), Color.parseColor("#5B21B6")) // 浅紫
            "NC", "ER", "OFF", "??", "--" -> Pair(Color.parseColor("#E2E8F0"), Color.parseColor("#475569"))
            else -> getDeterministicTonalColors(code)
        }
    }

    private fun getDeterministicTonalColors(code: String): Pair<Int, Int> {
        val hash = abs(code.uppercase(Locale.ROOT).hashCode())
        val hue = (hash % 360).toFloat()
        val bgHsv = floatArrayOf(hue, 0.25f, 0.95f) // 清新淡雅底色
        val textHsv = floatArrayOf(hue, 0.85f, 0.38f) // 高对比深色文字
        return Pair(Color.HSVToColor(bgHsv), Color.HSVToColor(textHsv))
    }

    fun getCountryBgColor(code: String): Int {
        return getCountryTonalColors(code).first
    }

    private fun getDeterministicColor(code: String): Int {
        return getCountryBgColor(code)
    }
}
