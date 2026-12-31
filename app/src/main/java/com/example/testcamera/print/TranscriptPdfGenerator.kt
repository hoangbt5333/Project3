package com.example.testcamera.print

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.testcamera.data.TranscriptEntry
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tạo file PDF khổ A4 (595 x 842 pt) từ [TranscriptPrintDocument] bằng Android PdfDocument.
 * Mọi file chỉ được lưu trong thư mục riêng [Context.getCacheDir]/print_jobs và được xóa khi thoát phiên.
 */
object TranscriptPdfGenerator {

    const val PAGE_WIDTH_PT = 595
    const val PAGE_HEIGHT_PT = 842
    private const val MARGIN_X = 36f
    private const val MARGIN_TOP = 34f
    private const val MARGIN_BOTTOM = 44f
    private const val CONTENT_WIDTH = PAGE_WIDTH_PT - MARGIN_X * 2f // 523 pt

    private const val CACHE_SUBDIR = "print_jobs"

    // Màu thương hiệu HUST
    private val COLOR_HUST_RED = Color.parseColor("#A71920")
    private val COLOR_HUST_GOLD = Color.parseColor("#F5A623")
    private val COLOR_TEXT_PRIMARY = Color.parseColor("#1C1C1E")
    private val COLOR_TEXT_SECONDARY = Color.parseColor("#4A5568")
    private val COLOR_BORDER = Color.parseColor("#CBD5E1")
    private val COLOR_ROW_ALT = Color.parseColor("#F8FAFC")
    private val COLOR_INFO_BG = Color.parseColor("#F4F6F9")
    private val COLOR_WATERMARK = Color.argb(28, 167, 25, 32)

    // Độ rộng cột bảng điểm (tổng = 523 pt)
    private val COL_WIDTHS = floatArrayOf(34f, 56f, 68f, 207f, 36f, 60f, 62f)
    private val COL_HEADERS = arrayOf("STT", "Học kỳ", "Mã HP", "Tên học phần", "TC", "Điểm chữ", "Điểm số")

    private val dateTimeFormat = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US)

    fun getPrintCacheDir(context: Context): File {
        val dir = File(context.cacheDir, CACHE_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /**
     * Xuất [TranscriptPrintDocument] ra file PDF A4 trong cache nội bộ của app.
     */
    fun generateTranscriptPdf(context: Context, doc: TranscriptPrintDocument): File {
        val outputFile = File(getPrintCacheDir(context), "transcript_${doc.jobCode}.pdf")
        val pdfDocument = PdfDocument()

        try {
            val totalPages = doc.pages.size.coerceAtLeast(1)
            var runningIndex = 1
            val printedAtText = dateTimeFormat.format(Date(doc.generatedAtMs))

            doc.pages.forEachIndexed { pageIdx, rows ->
                val pageInfo = PdfDocument.PageInfo.Builder(
                    PAGE_WIDTH_PT,
                    PAGE_HEIGHT_PT,
                    pageIdx + 1
                ).create()
                val page = pdfDocument.startPage(pageInfo)
                val canvas = page.canvas

                // Nền trắng
                canvas.drawColor(Color.WHITE)

                var cursorY = MARGIN_TOP
                if (pageIdx == 0) {
                    cursorY = drawFirstPageHeader(canvas, doc, cursorY)
                } else {
                    cursorY = drawContinuationHeader(canvas, doc, cursorY)
                }

                cursorY = drawTableHeader(canvas, cursorY)
                cursorY = drawTableRows(canvas, rows, runningIndex, cursorY)
                runningIndex += rows.size

                if (pageIdx == totalPages - 1) {
                    drawSummaryBlock(canvas, doc, cursorY + 12f)
                }

                if (doc.isVirtualMode) {
                    drawVirtualWatermark(canvas)
                }

                drawFooter(canvas, doc.jobCode, printedAtText, pageIdx + 1, totalPages, doc.isVirtualMode)
                pdfDocument.finishPage(page)
            }

            FileOutputStream(outputFile).use { fos ->
                pdfDocument.writeTo(fos)
            }
            return outputFile
        } finally {
            pdfDocument.close()
        }
    }

    /**
     * Tạo trang in thử tổng hợp (không chứa dữ liệu sinh viên) phục vụ kiểm tra từ Admin Dashboard.
     */
    fun generateTestPagePdf(
        context: Context,
        jobCode: String,
        printerMode: String,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val outputFile = File(getPrintCacheDir(context), "test_${jobCode}.pdf")
        val pdfDocument = PdfDocument()

        try {
            val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH_PT, PAGE_HEIGHT_PT, 1).create()
            val page = pdfDocument.startPage(pageInfo)
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)

            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_HUST_RED }
            canvas.drawRect(MARGIN_X, MARGIN_TOP, MARGIN_X + CONTENT_WIDTH, MARGIN_TOP + 64f, fillPaint)

            val goldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_HUST_GOLD }
            canvas.drawRect(MARGIN_X, MARGIN_TOP + 64f, MARGIN_X + CONTENT_WIDTH, MARGIN_TOP + 68f, goldPaint)

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 16f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("ĐẠI HỌC BÁCH KHOA HÀ NỘI", PAGE_WIDTH_PT / 2f, MARGIN_TOP + 28f, titlePaint)
            titlePaint.textSize = 12f
            canvas.drawText("TRANG IN THỬ HỆ THỐNG SMART KIOSK", PAGE_WIDTH_PT / 2f, MARGIN_TOP + 48f, titlePaint)

            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_TEXT_PRIMARY
                textSize = 12f
            }
            var y = MARGIN_TOP + 112f
            val lines = listOf(
                "Mã lệnh in thử: $jobCode",
                "Chế độ máy in: $printerMode",
                "Khổ giấy chuẩn: A4 (595 x 842 pt)",
                "Thời gian tạo: ${dateTimeFormat.format(Date(nowMs))}",
                "Nội dung: Kiểm tra font tiếng Việt (Ă Â Đ Ê Ô Ơ Ư - sắc huyền hỏi ngã nặng).",
                "Bảo mật: Trang thử nghiệm không chứa thông tin sinh viên hay dữ liệu sinh trắc học."
            )
            lines.forEach { line ->
                canvas.drawText(line, MARGIN_X + 12f, y, bodyPaint)
                y += 26f
            }

            if (printerMode == VirtualPdfPrinter.MODE_VIRTUAL) {
                drawVirtualWatermark(canvas)
            }
            drawFooter(canvas, jobCode, dateTimeFormat.format(Date(nowMs)), 1, 1, printerMode == VirtualPdfPrinter.MODE_VIRTUAL)
            pdfDocument.finishPage(page)

            FileOutputStream(outputFile).use { fos ->
                pdfDocument.writeTo(fos)
            }
            return outputFile
        } finally {
            pdfDocument.close()
        }
    }

    /**
     * Xóa an toàn một file PDF tạm.
     */
    fun cleanupJobFile(file: File?) {
        if (file == null) return
        runCatching {
            if (file.exists()) {
                file.delete()
            }
        }
    }

    /**
     * Xóa toàn bộ file PDF tạm trong thư mục cache của tính năng in.
     * Nên gọi mỗi khi kết thúc phiên sinh viên hoặc quay về KioskHomeFragment.
     */
    fun cleanupAllJobFiles(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, CACHE_SUBDIR)
            if (dir.exists()) {
                dir.listFiles()?.forEach { file ->
                    runCatching { file.delete() }
                }
            }
        }
    }

    private fun drawFirstPageHeader(
        canvas: Canvas,
        doc: TranscriptPrintDocument,
        startY: Float
    ): Float {
        var y = startY

        // Thanh tiêu đề đỏ HUST
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_HUST_RED }
        canvas.drawRect(MARGIN_X, y, MARGIN_X + CONTENT_WIDTH, y + 66f, headerPaint)

        // Đường nhấn vàng HUST
        val goldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_HUST_GOLD }
        canvas.drawRect(MARGIN_X, y + 66f, MARGIN_X + CONTENT_WIDTH, y + 70f, goldPaint)

        val schoolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("ĐẠI HỌC BÁCH KHOA HÀ NỘI", PAGE_WIDTH_PT / 2f, y + 26f, schoolPaint)

        val docTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 12.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val titleText = if (doc.isVirtualMode) {
            "BẢNG ĐIỂM HỌC TẬP (BẢN MÔ PHỎNG MÁY IN ẢO)"
        } else {
            "BẢNG ĐIỂM HỌC TẬP"
        }
        canvas.drawText(titleText, PAGE_WIDTH_PT / 2f, y + 48f, docTitlePaint)

        y += 84f

        // Khối thông tin sinh viên
        val boxRect = RectF(MARGIN_X, y, MARGIN_X + CONTENT_WIDTH, y + 64f)
        val boxFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_INFO_BG }
        val boxBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BORDER
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
        }
        canvas.drawRoundRect(boxRect, 4f, 4f, boxFill)
        canvas.drawRoundRect(boxRect, 4f, 4f, boxBorder)

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 9.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 9.5f
        }

        val col1X = MARGIN_X + 12f
        val col2X = MARGIN_X + 275f

        drawKeyValue(canvas, "Họ và tên:", doc.studentName, col1X, y + 19f, 56f, labelPaint, valuePaint)
        drawKeyValue(canvas, "MSSV:", doc.studentId, col2X, y + 19f, 46f, labelPaint, valuePaint)

        drawKeyValue(canvas, "Lớp:", doc.className, col1X, y + 36f, 56f, labelPaint, valuePaint)
        drawKeyValue(canvas, "Khoa:", doc.faculty, col2X, y + 36f, 46f, labelPaint, valuePaint)

        drawKeyValue(canvas, "Phạm vi in:", doc.semesterLabel, col1X, y + 53f, 56f, labelPaint, valuePaint)
        drawKeyValue(canvas, "Số học phần:", "${doc.entries.size} học phần", col2X, y + 53f, 66f, labelPaint, valuePaint)

        return y + 78f
    }

    private fun drawContinuationHeader(
        canvas: Canvas,
        doc: TranscriptPrintDocument,
        startY: Float
    ): Float {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_HUST_RED
            textSize = 11f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("BẢNG ĐIỂM HỌC TẬP (TIẾP THEO) — ${doc.studentName} (${doc.studentId})", MARGIN_X, startY + 14f, paint)

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_HUST_GOLD
            strokeWidth = 1.5f
        }
        canvas.drawLine(MARGIN_X, startY + 21f, MARGIN_X + CONTENT_WIDTH, startY + 21f, linePaint)
        return startY + 32f
    }

    private fun drawKeyValue(
        canvas: Canvas,
        label: String,
        value: String,
        x: Float,
        y: Float,
        valueOffset: Float,
        labelPaint: Paint,
        valuePaint: Paint
    ) {
        canvas.drawText(label, x, y, labelPaint)
        canvas.drawText(value, x + valueOffset, y, valuePaint)
    }

    private fun drawTableHeader(canvas: Canvas, startY: Float): Float {
        val rowHeight = 24f
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_HUST_RED }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(90, 255, 255, 255)
            strokeWidth = 0.6f
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 8.8f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        canvas.drawRect(MARGIN_X, startY, MARGIN_X + CONTENT_WIDTH, startY + rowHeight, bgPaint)

        var colX = MARGIN_X
        for (i in COL_WIDTHS.indices) {
            val colW = COL_WIDTHS[i]
            val textX = colX + colW / 2f
            canvas.drawText(COL_HEADERS[i], textX, startY + 15.5f, textPaint)
            if (i < COL_WIDTHS.lastIndex) {
                canvas.drawLine(colX + colW, startY, colX + colW, startY + rowHeight, borderPaint)
            }
            colX += colW
        }

        return startY + rowHeight
    }

    private fun drawTableRows(
        canvas: Canvas,
        rows: List<TranscriptEntry>,
        startIndex: Int,
        startY: Float
    ): Float {
        val rowAltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_ROW_ALT }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BORDER
            style = Paint.Style.STROKE
            strokeWidth = 0.6f
        }
        val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 8.5f
            textAlign = Paint.Align.CENTER
        }
        val boldCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_HUST_RED
            textSize = 8.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val subjectPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 8.5f
        }

        var y = startY
        rows.forEachIndexed { idx, entry ->
            val subjectColWidth = (COL_WIDTHS[3] - 10f).toInt().coerceAtLeast(60)
            val layout = StaticLayout.Builder.obtain(
                entry.subjectName,
                0,
                entry.subjectName.length,
                subjectPaint,
                subjectColWidth
            )
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(1f, 1.0f)
                .setMaxLines(2)
                .build()

            val rowHeight = maxOf(22f, layout.height + 10f)

            if (idx % 2 == 1) {
                canvas.drawRect(MARGIN_X, y, MARGIN_X + CONTENT_WIDTH, y + rowHeight, rowAltPaint)
            }
            canvas.drawRect(MARGIN_X, y, MARGIN_X + CONTENT_WIDTH, y + rowHeight, borderPaint)

            val baselineY = y + rowHeight / 2f + 3f
            var colX = MARGIN_X

            // 0: STT
            canvas.drawText((startIndex + idx).toString(), colX + COL_WIDTHS[0] / 2f, baselineY, centerPaint)
            colX += COL_WIDTHS[0]
            canvas.drawLine(colX, y, colX, y + rowHeight, borderPaint)

            // 1: Học kỳ
            canvas.drawText(entry.semester, colX + COL_WIDTHS[1] / 2f, baselineY, centerPaint)
            colX += COL_WIDTHS[1]
            canvas.drawLine(colX, y, colX, y + rowHeight, borderPaint)

            // 2: Mã HP
            canvas.drawText(entry.subjectCode, colX + COL_WIDTHS[2] / 2f, baselineY, centerPaint)
            colX += COL_WIDTHS[2]
            canvas.drawLine(colX, y, colX, y + rowHeight, borderPaint)

            // 3: Tên học phần (StaticLayout căn giữa theo chiều dọc)
            canvas.save()
            val textTop = y + (rowHeight - layout.height) / 2f
            canvas.translate(colX + 5f, textTop)
            layout.draw(canvas)
            canvas.restore()
            colX += COL_WIDTHS[3]
            canvas.drawLine(colX, y, colX, y + rowHeight, borderPaint)

            // 4: TC
            canvas.drawText(entry.credits.toString(), colX + COL_WIDTHS[4] / 2f, baselineY, centerPaint)
            colX += COL_WIDTHS[4]
            canvas.drawLine(colX, y, colX, y + rowHeight, borderPaint)

            // 5: Điểm chữ
            canvas.drawText(entry.letterGrade, colX + COL_WIDTHS[5] / 2f, baselineY, boldCenterPaint)
            colX += COL_WIDTHS[5]
            canvas.drawLine(colX, y, colX, y + rowHeight, borderPaint)

            // 6: Điểm số
            val scoreText = entry.score?.let { String.format(Locale.US, "%.1f", it) } ?: "—"
            canvas.drawText(scoreText, colX + COL_WIDTHS[6] / 2f, baselineY, centerPaint)

            y += rowHeight
        }

        return y
    }

    private fun drawSummaryBlock(canvas: Canvas, doc: TranscriptPrintDocument, startY: Float) {
        if (startY + 56f > PAGE_HEIGHT_PT - MARGIN_BOTTOM) return

        val rect = RectF(MARGIN_X, startY, MARGIN_X + CONTENT_WIDTH, startY + 46f)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_INFO_BG }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_HUST_RED
            style = Paint.Style.STROKE
            strokeWidth = 0.9f
        }
        canvas.drawRoundRect(rect, 4f, 4f, fillPaint)
        canvas.drawRoundRect(rect, 4f, 4f, borderPaint)

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 9f
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_HUST_RED
            textSize = 11.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val gpa4Text = doc.gpaScale4?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
        val gpa10Text = doc.gpaScale10?.let { String.format(Locale.US, "%.2f", it) } ?: "—"

        canvas.drawText("Tổng tín chỉ", MARGIN_X + 24f, startY + 17f, labelPaint)
        canvas.drawText("${doc.totalCredits} TC", MARGIN_X + 24f, startY + 35f, valuePaint)

        canvas.drawText("GPA (Hệ 4.0)", MARGIN_X + 200f, startY + 17f, labelPaint)
        canvas.drawText(gpa4Text, MARGIN_X + 200f, startY + 35f, valuePaint)

        canvas.drawText("Điểm TB (Hệ 10)", MARGIN_X + 370f, startY + 17f, labelPaint)
        canvas.drawText(gpa10Text, MARGIN_X + 370f, startY + 35f, valuePaint)
    }

    private fun drawVirtualWatermark(canvas: Canvas) {
        val watermarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_WATERMARK
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.save()
        canvas.rotate(-32f, PAGE_WIDTH_PT / 2f, PAGE_HEIGHT_PT / 2f)
        canvas.drawText("MÁY IN ẢO — CHỈ DÙNG KIỂM THỬ", PAGE_WIDTH_PT / 2f, PAGE_HEIGHT_PT / 2f, watermarkPaint)
        canvas.restore()
    }

    private fun drawFooter(
        canvas: Canvas,
        jobCode: String,
        printedAtText: String,
        pageNumber: Int,
        totalPages: Int,
        isVirtualMode: Boolean
    ) {
        val footerTop = PAGE_HEIGHT_PT - MARGIN_BOTTOM + 8f
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BORDER
            strokeWidth = 0.7f
        }
        canvas.drawLine(MARGIN_X, footerTop, MARGIN_X + CONTENT_WIDTH, footerTop, linePaint)

        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 8f
        }
        val modeNote = if (isVirtualMode) " • Máy in ảo (không có giá trị pháp lý)" else ""
        canvas.drawText("Mã phiếu: $jobCode • $printedAtText$modeNote", MARGIN_X, footerTop + 14f, footerPaint)

        footerPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("Trang $pageNumber/$totalPages", MARGIN_X + CONTENT_WIDTH, footerTop + 14f, footerPaint)
    }
}
