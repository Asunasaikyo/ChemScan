package com.lab.chemscan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.net.URLEncoder

object ZoneQrHelper {

    private const val ANCHOR_KEY = "chemscan_zone="

    fun stripChemScanAnchor(url: String): String {
        val trimmed = url.trim()
        val hashIdx = trimmed.indexOf('#')
        if (hashIdx < 0) return trimmed
        val beforeHash = trimmed.substring(0, hashIdx)
        val fragment = trimmed.substring(hashIdx + 1)
        val keptParts = fragment.split('&')
            .filter { it.isNotBlank() && !it.startsWith(ANCHOR_KEY) }
        return if (keptParts.isEmpty()) beforeHash else "$beforeHash#${keptParts.joinToString("&")}"
    }

    fun buildZoneQrContent(zone: LabZone, fallbackUrl: String = SyncManager.DEFAULT_DOCS_URL): String {
        val rawUrl = zone.sheetUrl.trim()
        val base = if (rawUrl.isNotEmpty() && rawUrl != SyncManager.DEFAULT_DOCS_URL) {
            rawUrl
        } else {
            fallbackUrl.trim().ifEmpty { SyncManager.DEFAULT_DOCS_URL }
        }
        val cleanBase = stripChemScanAnchor(base)
        val encoded = URLEncoder.encode(zone.name.trim(), "UTF-8")
        val sep = if (cleanBase.contains('#')) "&" else "#"
        return "$cleanBase$sep$ANCHOR_KEY$encoded"
    }

    fun extractZoneHintFromQr(rawCode: String): String? {
        val idx = rawCode.indexOf(ANCHOR_KEY)
        if (idx < 0) return null
        val tail = rawCode.substring(idx + ANCHOR_KEY.length).substringBefore("&")
        if (tail.isBlank()) return null
        return try {
            URLDecoder.decode(tail, "UTF-8").trim()
        } catch (_: Exception) {
            tail.trim()
        }
    }

    fun extractTabParam(url: String): String? {
        val clean = stripChemScanAnchor(url)
        val regex = Regex("(?:[?#&])(tab|sheet|gid)=([^&#]+)", RegexOption.IGNORE_CASE)
        val match = regex.find(clean) ?: return null
        return match.groupValues.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun createZoneStickerBitmap(zoneName: String, qrContent: String): Bitmap {
        val w = 900
        val h = 1120
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        // 顶部蓝色条
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F4C81") }
        canvas.drawRect(0f, 0f, w.toFloat(), 130f, headerPaint)

        val subTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("实验室试剂分区二维码", w / 2f, 80f, subTitlePaint)

        // 分区大标题
        val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            textSize = 62f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText(zoneName, w / 2f, 225f, zonePaint)

        // 生成 QR 码
        val qrSize = 640
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 2
        )
        val matrix = QRCodeWriter().encode(qrContent, BarcodeFormat.QR_CODE, qrSize, qrSize, hints)
        val qrLeft = (w - qrSize) / 2
        val qrTop = 275
        val qrPaint = Paint().apply { color = Color.BLACK }
        for (x in 0 until qrSize) {
            for (y in 0 until qrSize) {
                if (matrix.get(x, y)) {
                    canvas.drawPoint((qrLeft + x).toFloat(), (qrTop + y).toFloat(), qrPaint)
                }
            }
        }

        // 底部双用说明
        val footPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334155")
            textSize = 30f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("微信扫一扫：直达本区在线表格查种类/余量", w / 2f, 990f, footPaint)
        canvas.drawText("ChemScan 扫一扫：自动锁定本区拍照录入", w / 2f, 1045f, footPaint)

        // 外边框
        val borderPaint = Paint().apply {
            color = Color.parseColor("#CBD5E1")
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        canvas.drawRect(3f, 3f, w - 3f, h - 3f, borderPaint)

        return bmp
    }

    fun saveStickerToCache(context: Context, zoneName: String, bitmap: Bitmap): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeName = zoneName.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
        val file = File(dir, "ChemScan_Zone_${safeName}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return file
    }
}
