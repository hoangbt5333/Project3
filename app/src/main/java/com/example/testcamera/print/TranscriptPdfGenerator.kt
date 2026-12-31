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
import android.text.TextUtils
import com.example.testcamera.data.TranscriptEntry
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Kết quả xuất PDF bảng điểm gồm file và số trang thực tế sau khi phân trang theo chiều cao.
 */
data class GeneratedPdfResult(
    val file: File,
    val rowPages: List<List<TranscriptEntry>>,
    val pageCount: Int
)

/**
 * Tạo file PDF khổ A4 (595 x 842 pt) từ [TranscriptPrintDocument] bằng Android PdfDocument.
 * Mọi file tạm chỉ được lưu trong thư mục riêng [Context.getCacheDir]/print_jobs và được xóa khi thoát phiên.
 */
object TranscriptPdfGenerator {

    const val PAGE_WIDTH_PT = 595
    const val PAGE_HEIGHT_PT = 842
    private const val MARGIN_X = 36f
    private const val MARGIN_TOP = 34f
    private const val MARGIN_BOTTOM = 44f
    private const val CONTENT_WIDTH = PAGE_WIDTH_PT - MARGIN_X * 2f // 523 pt
    private const val FOOTER_TOP_Y = PAGE_HEIGHT_PT - MARGIN_BOTTOM + 8f // 806 pt
    private const val CONTENT_BOTTOM_Y = FOOTER_TOP_Y - 8f // 798 pt
    private const val FIRST_PAGE_TABLE_TOP_Y = MARGIN_TOP + 84f + 78f + 24f // 220 pt
    private const val NEXT_PAGE_TABLE_TOP_Y = MARGIN_TOP + 32f + 24f // 90 pt
    private const val SUMMARY_BLOCK_TOP_GAP = 12f
    private const val SUMMARY_BLOCK_HEIGHT = 46f
    private const val SUMMARY_TOTAL_HEIGHT = SUMMARY_BLOCK_TOP_GAP + SUMMARY_BLOCK_HEIGHT // 58 pt
    private const val SUBJECT_MAX_LINES = 3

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

    // SimpleDateFormat không thread-safe nên tạo mới mỗi lần format.
    private fun formatTimestamp(ms: Long): String {
        return SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US).format(Date(ms))
    }

    fun getPrintCacheDir(context: Context): File {
        val dir = File(context.cacheDir, CACHE_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun listJobFiles(context: Context): List<File> {
        val dir = File(context.cacheDir, CACHE_SUBDIR)
        if (!dir.exists()) return emptyList()
        return dir.listFiles()?.filter { it.isFile }.orEmpty()
    }

    /**
     * Xuất [TranscriptPrintDocument] ra file PDF A4 trong cache nội bộ của app.
     * Phân trang theo chiều cao thực tế (pt) để không tràn footer hoặc mất khối tổng kết GPA/TC.
     */
    fun generateTranscriptPdf(context: Context, doc: TranscriptPrintDocument): GeneratedPdfResult {
        val outputFile = File(getPrintCacheDir(context), "transcript_${doc.jobCode}.pdf")
        val pdfDocument = PdfDocument()

        val subjectPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 8.5f
        }
        val subjectColWidth = (COL_WIDTHS[3] - 10f).toInt().coerceAtLeast(60)
        val pagination = TranscriptDocumentBuilder.paginateByHeight(
            entries = doc.entries,
            firstPageMaxHeightPt = CONTENT_BOTTOM_Y - FIRST_PAGE_TABLE_TOP_Y,
            nextPageMaxHeightPt = CONTENT_BOTTOM_Y - NEXT_PAGE_TABLE_TOP_Y,
            summaryBlockHeightPt = SUMMARY_TOTAL_HEIGHT,
            measureRowHeightPt = { entry ->
                val layout = buildSubjectLayout(entry.subjectName, subjectPaint, subjectColWidth)
                maxOf(22f, layout.height + 10f)
            }
        )
        val rowPages = if (pagination.pages.isEmpty()) listOf(emptyList()) else pagination.pages
        val totalPages = rowPages.size + if (pagination.requiresExtraSummaryPage) 1 else 0

        try {
            var runningIndex = 1
            val printedAtText = formatTimestamp(doc.generatedAtMs)

            rowPages.forEachIndexed { pageIdx, rows ->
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
                cursorY = if (pageIdx == 0) {
                    drawFirstPageHeader(canvas, doc, cursorY)
                } else {
                    drawContinuationHeader(canvas, doc, cursorY)
                }

                cursorY = drawTableHeader(canvas, cursorY)
                cursorY = drawTableRows(canvas, rows, runningIndex, cursorY, subjectPaint, subjectColWidth)
                runningIndex += rows.size

                if (pageIdx == rowPages.lastIndex && !pagination.requiresExtraSummaryPage) {
                    drawSummaryBlock(canvas, doc, cursorY + SUMMARY_BLOCK_TOP_GAP)
                }

                if (doc.isVirtualMode) {
                    drawVirtualWatermark(canvas)
                }

                drawFooter(canvas, doc.jobCode, printedAtText, pageIdx + 1, totalPages, doc.isVirtualMode)
                pdfDocument.finishPage(page)
            }

            if (pagination.requiresExtraSummaryPage) {
                val pageNumber = rowPages.size + 1
                val pageInfo = PdfDocument.PageInfo.Builder(
                    PAGE_WIDTH_PT,
                    PAGE_HEIGHT_PT,
                    pageNumber
                ).create()
                val page = pdfDocument.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                val cursorY = drawContinuationHeader(canvas, doc, MARGIN_TOP)
                drawSummaryBlock(canvas, doc, cursorY + SUMMARY_BLOCK_TOP_GAP)

                if (doc.isVirtualMode) {
                    drawVirtualWatermark(canvas)
                }

                drawFooter(canvas, doc.jobCode, printedAtText, pageNumber, totalPages, doc.isVirtualMode)
                pdfDocument.finishPage(page)
            }

            FileOutputStream(outputFile).use { fos ->
                pdfDocument.writeTo(fos)
            }
            return GeneratedPdfResult(
                file = outputFile,
                rowPages = rowPages,
                pageCount = totalPages
            )
        } catch (t: Throwable) {
            cleanupJobFile(outputFile)
            throw t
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
        isVirtual: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val outputFile = File(getPrintCacheDir(context), "test_${jobCode}.pdf")
        try {
            FileOutputStream(outputFile).use { fos ->
                writeTestPagePdf(fos, jobCode, printerMode, isVirtual, nowMs)
            }
            return outputFile
        } catch (t: Throwable) {
            cleanupJobFile(outputFile)
            throw t
        }
    }

    /**
     * Ghi trực tiếp trang in thử A4 (không chứa dữ liệu cá nhân) vào [outputStream],
     * dùng cho xuất PDF kiểm tra layout/font tiếng Việt qua Storage Access Framework.
     */
    fun writeTestPagePdf(
        outputStream: OutputStream,
        jobCode: String,
        printerMode: String,
        isVirtual: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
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
            val formattedNow = formatTimestamp(nowMs)
            var y = MARGIN_TOP + 112f
            val lines = listOf(
                "Mã lệnh in thử: $jobCode",
                "Chế độ máy in: $printerMode",
                "Khổ giấy chuẩn: A4 (595 x 842 pt)",
                "Thời gian tạo: $formattedNow",
                "Nội dung: Kiểm tra font tiếng Việt (Ă Â Đ Ê Ô Ơ Ư - sắc huyền hỏi ngã nặng).",
                "Bảo mật: Trang thử nghiệm không chứa thông tin sinh viên hay dữ liệu sinh trắc học."
            )
            lines.forEach { line ->
                drawEllipsizedText(canvas, line, MARGIN_X + 12f, y, CONTENT_WIDTH - 24f, bodyPaint)
                y += 26f
            }

            if (isVirtual) {
                drawVirtualWatermark(canvas)
            }
            drawFooter(canvas, jobCode, formattedNow, 1, 1, isVirtual)
            pdfDocument.finishPage(page)
            pdfDocument.writeTo(outputStream)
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
        val col1MaxRight = col2X - 10f
        val col2MaxRight = MARGIN_X + CONTENT_WIDTH - 10f

        drawKeyValue(canvas, "Họ và tên:", doc.studentName, col1X, y + 19f, 56f, col1MaxRight, labelPaint, valuePaint)
        drawKeyValue(canvas, "MSSV:", doc.studentId, col2X, y + 19f, 46f, col2MaxRight, labelPaint, valuePaint)

        drawKeyValue(canvas, "Lớp:", doc.className, col1X, y + 36f, 56f, col1MaxRight, labelPaint, valuePaint)
        drawKeyValue(canvas, "Khoa:", doc.faculty, col2X, y + 36f, 46f, col2MaxRight, labelPaint, valuePaint)

        drawKeyValue(canvas, "Phạm vi in:", doc.semesterLabel, col1X, y + 53f, 56f, col1MaxRight, labelPaint, valuePaint)
        drawKeyValue(canvas, "Số học phần:", "${doc.entries.size} học phần", col2X, y + 53f, 66f, col2MaxRight, labelPaint, valuePaint)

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
        drawEllipsizedText(
            canvas = canvas,
            text = "BẢNG ĐIỂM HỌC TẬP (TIẾP THEO) — ${doc.studentName} (${doc.studentId})",
            x = MARGIN_X,
            y = startY + 14f,
            maxWidth = CONTENT_WIDTH,
            paint = paint
        )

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
        maxRightX: Float,
        labelPaint: Paint,
        valuePaint: Paint
    ) {
        canvas.drawText(label, x, y, labelPaint)
        val valueX = x + valueOffset
        drawEllipsizedText(canvas, value, valueX, y, (maxRightX - valueX).coerceAtLeast(24f), valuePaint)
    }

    private fun drawEllipsizedText(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        paint: Paint
    ) {
        val ellipsized = TextUtils.ellipsize(
            text,
            TextPaint(paint),
            maxWidth.coerceAtLeast(16f),
            TextUtils.TruncateAt.END
        )
        canvas.drawText(ellipsized, 0, ellipsized.length, x, y, paint)
    }

    private fun buildSubjectLayout(
        subjectName: String,
        subjectPaint: TextPaint,
        subjectColWidth: Int
    ): StaticLayout {
        return StaticLayout.Builder.obtain(
            subjectName,
            0,
            subjectName.length,
            subjectPaint,
            subjectColWidth
        )
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(1f, 1.0f)
            .setMaxLines(SUBJECT_MAX_LINES)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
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
        startY: Float,
        subjectPaint: TextPaint,
        subjectColWidth: Int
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

        var y = startY
        rows.forEachIndexed { idx, entry ->
            val layout = buildSubjectLayout(entry.subjectName, subjectPaint, subjectColWidth)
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
        val rect = RectF(MARGIN_X, startY, MARGIN_X + CONTENT_WIDTH, startY + SUMMARY_BLOCK_HEIGHT)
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
        val footerTop = FOOTER_TOP_Y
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
