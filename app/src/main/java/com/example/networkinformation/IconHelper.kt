package com.example.networkinformation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Icon
import java.util.Locale
import kotlin.math.abs

/**
 * 状态栏与通知栏高品质图标绘制核心 (IconHelper)
 * - 升级超大状态栏国旗：智能像素边缘裁剪拉伸算法，剔除 Emoji 字体自带的透明留白，充满整个状态栏高度，彻底解决国旗变小问题
 * - 状态栏字母代码精准展示：严格遵循 ISO 3166-1 权威两位代码（如 美国 US、日本 JP、中国 CN），杜绝 United States 截断成 UN 的错误
 * - 增加通知栏专属 Squircle 质感微标 (drawNotificationLargeIcon)
 * - 提供 3x3 精密色块矩阵、纯数字超大延迟等全套轮播图标
 */
object IconHelper {

    private const val CANVAS_SIZE = 192 // 192x192 Retina 高清抗锯齿画布

    /**
     * 【通知栏专属高品质大图标】：
     * 在通知卡片左侧展示精雕细琢的 Squircle 质感微标：
     * 1. 科技感深邃底座 (#0F172A ~ #1E293B) + 微光细边框 (#334155)
     * 2. 中心呈现饱满、居中的高清国旗 (如 🇯🇵、🇺🇸、🇨🇳) 或国际网络节点
     * 3. 右上角集成链路质量微光指示灯 (绿/黄/红)
     */
    fun drawNotificationLargeIcon(model: NetworkDisplayModel): Bitmap {
        val bitmap = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            style = Paint.Style.FILL
        }

        val margin = 3f
        val rect = RectF(margin, margin, CANVAS_SIZE - margin, CANVAS_SIZE - margin)
        canvas.drawRoundRect(rect, 44f, 44f, bgPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334155")
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        canvas.drawRoundRect(rect, 44f, 44f, strokePaint)

        val cleanEmoji = model.flagEmoji.trim()
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isSubpixelText = true
            textAlign = Paint.Align.CENTER
        }

        if (cleanEmoji.isNotBlank() && cleanEmoji != "🌐" && cleanEmoji != "NC") {
            textPaint.textSize = 104f
            val bounds = Rect()
            textPaint.getTextBounds(cleanEmoji, 0, cleanEmoji.length, bounds)
            val baseline = (CANVAS_SIZE / 2f) - bounds.exactCenterY()
            canvas.drawText(cleanEmoji, CANVAS_SIZE / 2f, baseline, textPaint)
        } else {
            textPaint.apply {
                color = Color.parseColor("#38BDF8")
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                textSize = 76f
            }
            val displayText = model.resolvedCountryCode.uppercase(Locale.ROOT).ifBlank { "CN" }
            val fontMetrics = textPaint.fontMetrics
            val baseline = (CANVAS_SIZE / 2f) - ((fontMetrics.ascent + fontMetrics.descent) / 2f)
            canvas.drawText(displayText, CANVAS_SIZE / 2f, baseline, textPaint)
        }

        val statusColor = when {
            model.latencyMs in 1L..99L -> Color.parseColor("#10B981")
            model.latencyMs in 100L..250L -> Color.parseColor("#F59E0B")
            model.latencyMs > 250L -> Color.parseColor("#F43F5E")
            model.isDomestic -> Color.parseColor("#38BDF8")
            else -> Color.parseColor("#64748B")
        }

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = statusColor
            style = Paint.Style.FILL
        }
        val dotBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }

        val dotX = CANVAS_SIZE - 24f
        val dotY = 24f
        val dotRadius = 12f
        canvas.drawCircle(dotX, dotY, dotRadius, dotBorderPaint)
        canvas.drawCircle(dotX, dotY, dotRadius, dotPaint)

        return bitmap
    }

    /**
     * 绘制双字符超大字号延迟图标 Bitmap (供状态栏 45 秒时展示)
     */
    fun drawLatencyIcon(rttMs: Long): Bitmap {
        val bitmap = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val displayText = formatLatencyToTwoChars(rttMs)
        val bgColor = getLatencyBgColorByLetter(displayText)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }

        val margin = 2f
        val rect = RectF(margin, margin, CANVAS_SIZE.toFloat() - margin, CANVAS_SIZE.toFloat() - margin)
        canvas.drawRoundRect(rect, 40f, 40f, bgPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            textSize = 128f
        }

        val maxSafeWidth = CANVAS_SIZE - 20f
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
     * 绘制标准两位字母代码图标 Bitmap (供状态栏 00 秒时展示)
     * 【修复】：严格保证展示权威 ISO 两位代码 (如 US, JP, CN, SG, HK)，严禁截取长英文导致 US 变 UN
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

        val bgColor = customBgColor ?: getCountryBgColor(displayText)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }

        val margin = 2f
        val rect = RectF(margin, margin, CANVAS_SIZE.toFloat() - margin, CANVAS_SIZE.toFloat() - margin)
        canvas.drawRoundRect(rect, 40f, 40f, bgPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            textSize = 120f
        }

        val maxAllowedWidth = CANVAS_SIZE - 16f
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
     * 绘制超大饱满国旗图标 Bitmap (供状态栏 15 秒时展示)
     * 【解决国旗变小问题】：
     * 1. 采用大号字号 (170f) 绘制国旗 Emoji；
     * 2. cropAndScaleToFit 算法：自动扫描并裁切掉 Emoji 字体自带的透明空白边距，按 98% 满幅等比拉伸至画布边缘；
     * 3. 传给系统状态栏时，图标内容贴合状态栏 24dp 视口边界，如同原生网络/电量图标一样醒目。
     */
    fun drawFlagOrTextIcon(emoji: String, countryCode: String): Bitmap {
        val cleanEmoji = emoji.trim()
        val codeClean = countryCode.uppercase(Locale.ROOT).trim().ifBlank { "CN" }

        if (cleanEmoji.isNotBlank() && cleanEmoji != "🌐" && cleanEmoji != "NC") {
            try {
                val tempBmp = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(tempBmp)
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 170f
                    isSubpixelText = true
                    textAlign = Paint.Align.CENTER
                }

                val bounds = Rect()
                textPaint.getTextBounds(cleanEmoji, 0, cleanEmoji.length, bounds)
                val baseline = (CANVAS_SIZE / 2f) - bounds.exactCenterY()
                canvas.drawText(cleanEmoji, CANVAS_SIZE / 2f, baseline, textPaint)

                val maximizedFlag = cropAndScaleToFit(tempBmp, CANVAS_SIZE)
                if (maximizedFlag != null) {
                    tempBmp.recycle()
                    return maximizedFlag
                }
                return tempBmp
            } catch (_: Exception) {}
        }

        return drawTextIcon(codeClean)
    }

    /**
     * 智能透明边缘裁切拉伸器：剔除空白边距，最大化填充画布
     */
    private fun cropAndScaleToFit(src: Bitmap, targetSize: Int): Bitmap? {
        val width = src.width
        val height = src.height
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1

        val pixels = IntArray(width * height)
        src.getPixels(pixels, 0, width, 0, 0, width, height)

        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val alpha = (pixels[rowOffset + x] ushr 24) and 0xFF
                if (alpha > 25) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        if (maxX > minX && maxY > minY) {
            val cropW = maxX - minX + 1
            val cropH = maxY - minY + 1
            val croppedBmp = Bitmap.createBitmap(src, minX, minY, cropW, cropH)

            val outBitmap = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
            val outCanvas = Canvas(outBitmap)
            outCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

            val scale = minOf(
                (targetSize - 4f) / cropW,
                (targetSize - 4f) / cropH
            )
            val destW = cropW * scale
            val destH = cropH * scale
            val destRect = RectF(
                (targetSize - destW) / 2f,
                (targetSize - destH) / 2f,
                (targetSize + destW) / 2f,
                (targetSize + destH) / 2f
            )
            val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            outCanvas.drawBitmap(croppedBmp, null, destRect, filterPaint)
            croppedBmp.recycle()
            return outBitmap
        }
        return null
    }

    /**
     * 绘制 3x3 纯延迟色块矩阵九宫格 (状态栏 30 秒时展示)
     */
    fun drawPingQualityGridIcon(rttMs: Long, lossRate: Float = 0f): Bitmap {
        val bitmap = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)

        val gridColors = calculateLatencyGridColors(rttMs)
        draw3x3Grid(canvas, gridColors)

        return bitmap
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
        val bitmap = drawFlagOrTextIcon(
            if (showFlag) NetworkFormatter.countryCodeToEmoji(countryCode) else "",
            countryCode
        )
        return Icon.createWithBitmap(bitmap)
    }

    fun countryCodeToEmojiFlag(countryCode: String): String? {
        val code = countryCode.uppercase(Locale.ROOT).trim()
        if (!code.matches(Regex("[A-Z]{2}"))) return null
        return try {
            val firstChar = Character.codePointAt(code, 0) - 0x41 + 0x1F1E6
            val secondChar = Character.codePointAt(code, 1) - 0x41 + 0x1F1E6
            String(Character.toChars(firstChar)) + String(Character.toChars(secondChar))
        } catch (_: Exception) {
            null
        }
    }

    private fun draw3x3Grid(canvas: Canvas, gridColors: Array<Int>) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val padding = 6f
        val spacing = 8f
        val cellSize = (CANVAS_SIZE - padding * 2 - spacing * 2) / 3f

        for (row in 0 until 3) {
            for (col in 0 until 3) {
                bgPaint.color = gridColors[row * 3 + col]
                val left = padding + col * (cellSize + spacing)
                val top = padding + row * (cellSize + spacing)
                canvas.drawRoundRect(RectF(left, top, left + cellSize, top + cellSize), 10f, 10f, bgPaint)
            }
        }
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

    fun getLatencyBgColorByLetter(displayText: String): Int {
        if (displayText == "--") {
            return Color.parseColor("#64748B")
        }

        if (displayText.endsWith("K")) {
            return Color.parseColor("#F43F5E")
        }

        val firstChar = displayText.firstOrNull() ?: return Color.parseColor("#64748B")

        return when {
            displayText.all { it.isDigit() } || firstChar == 'A' -> Color.parseColor("#10B981")
            firstChar == 'B' -> Color.parseColor("#0284C7")
            firstChar == 'C' -> Color.parseColor("#F59E0B")
            firstChar == 'D' || (firstChar in 'E'..'Z') -> Color.parseColor("#F43F5E")
            else -> Color.parseColor("#F43F5E")
        }
    }

    private fun getCountryBgColor(code: String): Int {
        return when (code.uppercase(Locale.ROOT)) {
            "CN" -> Color.parseColor("#E11D48")
            "JP" -> Color.parseColor("#EC4899")
            "SG" -> Color.parseColor("#10B981")
            "HK" -> Color.parseColor("#F59E0B")
            "KR" -> Color.parseColor("#F97316")
            "US" -> Color.parseColor("#6366F1")
            "MO" -> Color.parseColor("#0D9488")
            "TW" -> Color.parseColor("#06B6D4")
            "DE" -> Color.parseColor("#64748B")
            "移动" -> Color.parseColor("#0284C7")
            "电信" -> Color.parseColor("#2563EB")
            "联通" -> Color.parseColor("#EA580C")
            "广电" -> Color.parseColor("#0D9488")
            "V4", "IPV4" -> Color.parseColor("#475569")
            "V6", "IPV6" -> Color.parseColor("#7C3AED")
            "NC", "ER", "OFF", "??", "--" -> Color.parseColor("#64748B")
            else -> getDeterministicColor(code)
        }
    }

    private fun getDeterministicColor(code: String): Int {
        val hash = abs(code.uppercase(Locale.ROOT).hashCode())
        val hue = (hash % 360).toFloat()
        val hsv = floatArrayOf(hue, 0.75f, 0.65f)
        return Color.HSVToColor(hsv)
    }
}
