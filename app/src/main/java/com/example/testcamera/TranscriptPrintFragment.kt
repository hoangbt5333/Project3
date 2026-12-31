package com.example.testcamera

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.example.testcamera.data.GradeRepository
import com.example.testcamera.data.KioskSessionManager
import com.example.testcamera.data.Student
import com.example.testcamera.data.TranscriptEntry
import com.example.testcamera.print.PreparedPrintOutput
import com.example.testcamera.print.PrintPhase
import com.example.testcamera.print.PrintResult
import com.example.testcamera.print.PrinterProvider
import com.example.testcamera.print.PrinterStatus
import com.example.testcamera.print.TranscriptDocumentBuilder
import com.example.testcamera.print.TranscriptPdfGenerator
import com.example.testcamera.print.TranscriptPrintDocument
import com.example.testcamera.print.TranscriptPrintService
import java.io.File
import java.util.Locale

class TranscriptPrintFragment : Fragment() {

    private var currentStudent: Student? = null
    private var allGrades: List<TranscriptEntry> = emptyList()
    private var selectedSemester: String? = null
    private var copies: Int = TranscriptDocumentBuilder.MIN_COPIES

    private var currentDocument: TranscriptPrintDocument? = null
    private var currentPdfFile: File? = null
    private var pdfFileDescriptor: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var currentPageIndex: Int = 0
    private var currentPreviewBitmap: Bitmap? = null
    private var isPrinting: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_transcript_print, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // 1. Session guard bắt buộc
        val student = KioskSessionManager.currentStudent
        if (student == null || !KioskSessionManager.isSessionActive) {
            endSessionAndReturnHome()
            return
        }
        currentStudent = student
        allGrades = GradeRepository.getGradesByStudentId(student.studentId)

        // 2. Gia hạn timeout 90 giây trên mọi tương tác chạm
        val touchListener = View.OnTouchListener { _, _ ->
            KioskSessionManager.touchInactivity()
            false
        }
        view.findViewById<View>(R.id.rootTranscriptPrint)?.setOnTouchListener(touchListener)
        view.findViewById<View>(R.id.scrollSemesterFilters)?.setOnTouchListener(touchListener)
        view.findViewById<View>(R.id.scrollPdfPreview)?.setOnTouchListener(touchListener)

        // 3. Hiển thị thông tin sinh viên & chế độ máy in
        view.findViewById<TextView>(R.id.tvPrintStudentName)?.text = student.fullName
        view.findViewById<TextView>(R.id.tvPrintStudentDetails)?.text =
            "MSSV: ${student.studentId} • Lớp: ${student.className} • Khoa: ${student.faculty}"

        val activePrinter = PrinterProvider.getActivePrinter()
        view.findViewById<TextView>(R.id.tvPrintModeBadge)?.text = if (activePrinter.isVirtual) {
            "CHẾ ĐỘ MÁY IN ẢO • KHỔ A4"
        } else {
            "MÁY IN ${activePrinter.modeName} • KHỔ A4"
        }
        updatePrinterStatusBadge(view)

        // 4. Bộ lọc học kỳ (chọn bằng chạm, không cần bàn phím)
        renderSemesterChips(view)

        // 5. Bộ chọn số bản in (1..3)
        view.findViewById<Button>(R.id.btnCopiesMinus)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            if (isPrinting) return@setOnClickListener
            copies = TranscriptDocumentBuilder.clampCopies(copies - 1)
            updateCopiesUi(view)
        }
        view.findViewById<Button>(R.id.btnCopiesPlus)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            if (isPrinting) return@setOnClickListener
            copies = TranscriptDocumentBuilder.clampCopies(copies + 1)
            updateCopiesUi(view)
        }
        updateCopiesUi(view)

        // 6. Điều hướng trang PDF preview
        view.findViewById<Button>(R.id.btnPrevPage)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            if (currentPageIndex > 0) {
                currentPageIndex--
                renderCurrentPdfPage(view)
            }
        }
        view.findViewById<Button>(R.id.btnNextPage)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            val pageCount = pdfRenderer?.pageCount ?: 0
            if (currentPageIndex < pageCount - 1) {
                currentPageIndex++
                renderCurrentPdfPage(view)
            }
        }

        // 7. Hành động in / hủy
        view.findViewById<Button>(R.id.btnStartPrint)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            startPrintJob(view)
        }
        view.findViewById<Button>(R.id.btnCancelPrint)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            TranscriptPrintService.cancelActiveJob()
        }

        // 8. Điều hướng quay lại / kết thúc phiên
        view.findViewById<Button>(R.id.btnPrintBack)?.setOnClickListener {
            KioskSessionManager.touchInactivity()
            cleanupPreviewAndFiles()
            parentFragmentManager.popBackStack()
        }
        val endSessionAction = View.OnClickListener {
            endSessionAndReturnHome()
        }
        view.findViewById<Button>(R.id.btnPrintEndSessionTop)?.setOnClickListener(endSessionAction)
        view.findViewById<Button>(R.id.btnPrintEndSessionBottom)?.setOnClickListener(endSessionAction)

        KioskSessionManager.setOnSessionEndedListener {
            TranscriptPrintService.cancelActiveJob()
            activity?.runOnUiThread {
                cleanupPreviewAndFiles()
                (activity as? MainActivity)?.navigateToHome()
            }
        }

        // 9. Tạo bản xem trước đầu tiên
        rebuildPreview(view)
    }

    override fun onResume() {
        super.onResume()
        val root = view ?: return
        if (KioskSessionManager.isSessionActive && KioskSessionManager.currentStudent != null) {
            updatePrinterStatusBadge(root)
        }
    }

    override fun onDestroyView() {
        TranscriptPrintService.cancelActiveJob()
        cleanupPreviewAndFiles()
        super.onDestroyView()
    }

    private fun renderSemesterChips(rootView: View) {
        val ctx = context ?: return
        val container = rootView.findViewById<LinearLayout>(R.id.containerSemesterChips) ?: return
        container.removeAllViews()

        val options: List<Pair<String?, String>> = buildList {
            add(null to TranscriptDocumentBuilder.ALL_SEMESTERS_LABEL)
            TranscriptDocumentBuilder.extractSemesters(allGrades).forEach { sem ->
                add(sem to "HK $sem")
            }
        }

        options.forEach { (filterValue, label) ->
            val isSelected = selectedSemester == filterValue
            val chip = TextView(ctx).apply {
                text = label
                textSize = 12f
                paint.isFakeBoldText = true
                setPadding(24, 14, 24, 14)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = 10
                }
                if (isSelected) {
                    setBackgroundResource(R.drawable.btn_hust_primary)
                    setTextColor(Color.WHITE)
                } else {
                    setBackgroundResource(R.drawable.btn_hust_outline)
                    setTextColor(ContextCompat.getColor(ctx, R.color.hust_red))
                }
                setOnClickListener {
                    KioskSessionManager.touchInactivity()
                    if (isPrinting || selectedSemester == filterValue) return@setOnClickListener
                    selectedSemester = filterValue
                    renderSemesterChips(rootView)
                    rebuildPreview(rootView)
                }
            }
            container.addView(chip)
        }
    }

    private fun updateCopiesUi(rootView: View) {
        rootView.findViewById<TextView>(R.id.tvCopiesValue)?.text = copies.toString()
        rootView.findViewById<Button>(R.id.btnCopiesMinus)?.isEnabled = !isPrinting && copies > TranscriptDocumentBuilder.MIN_COPIES
        rootView.findViewById<Button>(R.id.btnCopiesPlus)?.isEnabled = !isPrinting && copies < TranscriptDocumentBuilder.MAX_COPIES
        updateSummaryStats(rootView)
    }

    private fun updateSummaryStats(rootView: View) {
        val doc = currentDocument
        val tvStats = rootView.findViewById<TextView>(R.id.tvPrintSummaryStats) ?: return
        if (doc == null) {
            tvStats.text = "0 HP • 0 TC • 0 trang"
            return
        }
        val gpa4 = doc.gpaScale4?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
        tvStats.text = "${doc.entries.size} HP • ${doc.totalCredits} TC • GPA $gpa4 • ${doc.pages.size} tr"
    }

    private fun updatePrinterStatusBadge(rootView: View) {
        val ctx = context ?: return
        val badge = rootView.findViewById<TextView>(R.id.tvPrinterStatusBadge) ?: return
        val status = PrinterProvider.getActivePrinter().getStatus()
        badge.text = "● ${status.displayName}"
        val colorRes = when (status) {
            PrinterStatus.READY -> R.color.status_success
            PrinterStatus.BUSY -> R.color.status_warning
            PrinterStatus.OUT_OF_PAPER,
            PrinterStatus.PAPER_JAM,
            PrinterStatus.OFFLINE -> R.color.status_error
        }
        badge.setTextColor(ContextCompat.getColor(ctx, colorRes))
    }

    private fun rebuildPreview(rootView: View) {
        val ctx = context ?: return
        val student = currentStudent ?: return

        closePdfRenderer()

        val previousFile = currentPdfFile
        val prepared = TranscriptPrintService.preparePreview(
            context = ctx,
            student = student,
            allEntries = allGrades,
            semesterFilter = selectedSemester,
            previousFile = previousFile
        )

        val scrollPreview = rootView.findViewById<View>(R.id.scrollPdfPreview)
        val layoutEmpty = rootView.findViewById<View>(R.id.layoutEmptyPrintState)
        val layoutPageNav = rootView.findViewById<View>(R.id.layoutPageNav)
        val btnPrint = rootView.findViewById<Button>(R.id.btnStartPrint)

        when (prepared) {
            is PreparedPrintOutput.EmptyTranscript -> {
                currentDocument = null
                currentPdfFile = null
                currentPageIndex = 0
                scrollPreview?.visibility = View.GONE
                layoutPageNav?.visibility = View.GONE
                layoutEmpty?.visibility = View.VISIBLE
                btnPrint?.isEnabled = false
                btnPrint?.alpha = 0.5f
                updateSummaryStats(rootView)
            }
            is PreparedPrintOutput.Ready -> {
                currentDocument = prepared.document
                currentPdfFile = prepared.pdfFile
                currentPageIndex = 0
                scrollPreview?.visibility = View.VISIBLE
                layoutPageNav?.visibility = View.VISIBLE
                layoutEmpty?.visibility = View.GONE
                btnPrint?.isEnabled = !isPrinting
                btnPrint?.alpha = if (!isPrinting) 1.0f else 0.5f
                updateSummaryStats(rootView)
                openPdfRenderer(prepared.pdfFile, rootView)
            }
        }
    }

    private fun openPdfRenderer(file: File, rootView: View) {
        try {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            pdfFileDescriptor = pfd
            pdfRenderer = renderer
            currentPageIndex = 0
            renderCurrentPdfPage(rootView)
        } catch (_: Exception) {
            closePdfRenderer()
            rootView.findViewById<View>(R.id.scrollPdfPreview)?.visibility = View.GONE
            rootView.findViewById<View>(R.id.layoutEmptyPrintState)?.visibility = View.VISIBLE
        }
    }

    private fun renderCurrentPdfPage(rootView: View) {
        val renderer = pdfRenderer ?: return
        val totalPages = renderer.pageCount
        if (totalPages <= 0) return
        val safeIndex = currentPageIndex.coerceIn(0, totalPages - 1)
        currentPageIndex = safeIndex

        val page = renderer.openPage(safeIndex)
        try {
            val scale = 2
            val width = page.width * scale
            val height = page.height * scale
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

            val imageView = rootView.findViewById<ImageView>(R.id.ivPdfPreviewPage)
            imageView?.setImageBitmap(bitmap)

            val oldBitmap = currentPreviewBitmap
            currentPreviewBitmap = bitmap
            if (oldBitmap != null && oldBitmap !== bitmap && !oldBitmap.isRecycled) {
                oldBitmap.recycle()
            }
        } finally {
            page.close()
        }

        rootView.findViewById<TextView>(R.id.tvPageIndicator)?.text = "Trang ${safeIndex + 1} / $totalPages"
        rootView.findViewById<Button>(R.id.btnPrevPage)?.apply {
            isEnabled = safeIndex > 0
            alpha = if (safeIndex > 0) 1.0f else 0.45f
        }
        rootView.findViewById<Button>(R.id.btnNextPage)?.apply {
            isEnabled = safeIndex < totalPages - 1
            alpha = if (safeIndex < totalPages - 1) 1.0f else 0.45f
        }
    }

    private fun startPrintJob(rootView: View) {
        if (isPrinting) return
        val doc = currentDocument ?: return
        val file = currentPdfFile ?: return

        isPrinting = true
        updateCopiesUi(rootView)
        updatePrinterStatusBadge(rootView)

        val cardProgress = rootView.findViewById<View>(R.id.cardPrintProgress)
        val tvMessage = rootView.findViewById<TextView>(R.id.tvPrintProgressMessage)
        val progressBar = rootView.findViewById<ProgressBar>(R.id.progressPrintBar)
        val btnCancel = rootView.findViewById<Button>(R.id.btnCancelPrint)
        val btnPrint = rootView.findViewById<Button>(R.id.btnStartPrint)

        cardProgress?.visibility = View.VISIBLE
        btnCancel?.visibility = View.VISIBLE
        btnPrint?.isEnabled = false
        btnPrint?.alpha = 0.5f
        btnPrint?.text = "Đang xử lý..."
        progressBar?.progress = 5
        tvMessage?.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_primary))
        tvMessage?.text = "Đang khởi tạo lệnh in ${doc.jobCode}..."

        TranscriptPrintService.submitPrintJob(
            document = doc,
            pdfFile = file,
            copies = copies,
            onProgress = { progress ->
                activity?.runOnUiThread {
                    if (!isAdded || view == null) return@runOnUiThread
                    progressBar?.progress = progress.progressPercent
                    tvMessage?.text = progress.message
                }
            },
            onComplete = { result ->
                activity?.runOnUiThread {
                    if (!isAdded || view == null) return@runOnUiThread
                    isPrinting = false
                    btnCancel?.visibility = View.GONE
                    updateCopiesUi(rootView)
                    updatePrinterStatusBadge(rootView)

                    val ctx = context ?: return@runOnUiThread
                    when (result) {
                        is PrintResult.Success -> {
                            progressBar?.progress = 100
                            tvMessage?.setTextColor(ContextCompat.getColor(ctx, R.color.status_success))
                            tvMessage?.text = "✅ Hoàn tất mô phỏng in ${result.pagesPrinted} trang (Mã: ${result.jobId})"
                            btnPrint?.isEnabled = true
                            btnPrint?.alpha = 1.0f
                            btnPrint?.text = "🖨  IN LẠI"
                        }
                        is PrintResult.Failure -> {
                            tvMessage?.setTextColor(ContextCompat.getColor(ctx, R.color.status_error))
                            tvMessage?.text = "⚠ ${result.message}"
                            btnPrint?.isEnabled = true
                            btnPrint?.alpha = 1.0f
                            btnPrint?.text = "↻  THỬ LẠI"
                        }
                        is PrintResult.Cancelled -> {
                            progressBar?.progress = 0
                            tvMessage?.setTextColor(ContextCompat.getColor(ctx, R.color.status_warning))
                            tvMessage?.text = PrintPhase.CANCELLED.displayName
                            btnPrint?.isEnabled = true
                            btnPrint?.alpha = 1.0f
                            btnPrint?.text = "🖨  IN BẢNG ĐIỂM"
                        }
                    }
                }
            }
        )
    }

    private fun closePdfRenderer() {
        runCatching { view?.findViewById<ImageView>(R.id.ivPdfPreviewPage)?.setImageDrawable(null) }
        currentPreviewBitmap?.let { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
        currentPreviewBitmap = null
        runCatching { pdfRenderer?.close() }
        pdfRenderer = null
        runCatching { pdfFileDescriptor?.close() }
        pdfFileDescriptor = null
    }

    private fun cleanupPreviewAndFiles() {
        closePdfRenderer()
        TranscriptPdfGenerator.cleanupJobFile(currentPdfFile)
        currentPdfFile = null
        currentDocument = null
    }

    private fun endSessionAndReturnHome() {
        TranscriptPrintService.cancelActiveJob()
        cleanupPreviewAndFiles()
        KioskSessionManager.endSession()
        (activity as? MainActivity)?.navigateToHome()
    }
}
