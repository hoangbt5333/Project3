package com.example.testcamera.print

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.util.ArrayDeque

/**
 * Máy in ảo mô phỏng đầy đủ vòng đời và kịch bản lỗi của máy in vật lý (bao gồm lỗi USB).
 * Fail-closed: kiểm tra file PDF tồn tại, không rỗng và khớp số trang trước khi báo thành công.
 * Không lưu trữ thông tin cá nhân hay điểm học phần trong nhật ký vận hành.
 */
class VirtualPdfPrinter(
    private val stepDelayMs: Long = DEFAULT_STEP_DELAY_MS,
    private val maxLogEntries: Int = DEFAULT_MAX_LOG_ENTRIES,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val pdfValidator: ((PrintJob) -> String?)? = ::defaultPdfValidator
) : TranscriptPrinter {

    companion object {
        const val MODE_VIRTUAL = "VIRTUAL"
        const val DEFAULT_STEP_DELAY_MS = 450L
        const val DEFAULT_MAX_LOG_ENTRIES = 50

        /**
         * Kiểm tra file PDF đầu vào trên Android runtime (fail-closed nếu file thiếu/rỗng/hỏng/lệch số trang).
         */
        fun defaultPdfValidator(job: PrintJob): String? {
            if (job.pdfFilePath.isBlank()) {
                return "Đường dẫn file PDF không hợp lệ."
            }
            val file = File(job.pdfFilePath)
            if (!file.exists() || !file.isFile) {
                return "Không tìm thấy file PDF bản in."
            }
            if (file.length() <= 0L) {
                return "File PDF bản in rỗng."
            }
            return runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val actualPages = renderer.pageCount
                        when {
                            actualPages <= 0 -> "File PDF không có trang nào."
                            actualPages != job.pageCount ->
                                "Số trang PDF không khớp ($actualPages/${job.pageCount})."
                            else -> null
                        }
                    }
                }
            }.getOrElse {
                "File PDF bị lỗi hoặc không đọc được."
            }
        }
    }

    override val modeName: String = MODE_VIRTUAL
    override val isVirtual: Boolean = true
    override val supportsSimulatedStatus: Boolean = true

    private val lock = Any()
    private var simulatedStatus: PrinterStatus = PrinterStatus.READY
    private val operationLogs = ArrayDeque<PrintLogEntry>()
    private var totalJobsCompleted: Int = 0
    private var totalPagesPrinted: Int = 0

    override fun getStatus(): PrinterStatus = synchronized(lock) { simulatedStatus }

    override fun setSimulatedStatus(status: PrinterStatus) {
        synchronized(lock) {
            simulatedStatus = status
        }
    }

    override fun getRecentLogs(): List<PrintLogEntry> = synchronized(lock) {
        operationLogs.toList()
    }

    override fun getTotalJobsCompleted(): Int = synchronized(lock) { totalJobsCompleted }

    override fun getTotalPagesPrinted(): Int = synchronized(lock) { totalPagesPrinted }

    override fun clearLogs() {
        synchronized(lock) {
            operationLogs.clear()
            totalJobsCompleted = 0
            totalPagesPrinted = 0
        }
    }

    override fun print(
        job: PrintJob,
        onProgress: (PrintProgress) -> Unit,
        isCancelled: () -> Boolean
    ): PrintResult {
        val currentStatus = getStatus()
        if (!currentStatus.isReady) {
            val message = statusToMessage(currentStatus)
            recordLog(job, PrintPhase.FAILED, message)
            onProgress(PrintProgress(job.jobId, PrintPhase.FAILED, 0, message))
            return PrintResult.Failure(job.jobId, currentStatus, message)
        }

        if (job.pageCount <= 0 || job.copies <= 0) {
            val message = "Dữ liệu bản in không hợp lệ."
            recordLog(job, PrintPhase.FAILED, message)
            onProgress(PrintProgress(job.jobId, PrintPhase.FAILED, 0, message))
            return PrintResult.Failure(job.jobId, currentStatus, message)
        }

        val validationError = pdfValidator?.invoke(job)
        if (validationError != null) {
            recordLog(job, PrintPhase.FAILED, validationError)
            onProgress(PrintProgress(job.jobId, PrintPhase.FAILED, 0, validationError))
            return PrintResult.Failure(job.jobId, currentStatus, validationError)
        }

        val totalPages = job.pageCount * job.copies

        val steps = listOf(
            Triple(PrintPhase.CONNECTING, 15, "Đang kết nối máy in ảo..."),
            Triple(PrintPhase.SPOOLING, 45, "Đang nạp $totalPages trang (${job.copies} bản)..."),
            Triple(PrintPhase.PRINTING, 80, "Đang mô phỏng in $totalPages trang A4...")
        )

        for ((phase, percent, message) in steps) {
            if (isCancelled()) {
                recordLog(job, PrintPhase.CANCELLED, "Người dùng đã hủy lệnh in")
                onProgress(PrintProgress(job.jobId, PrintPhase.CANCELLED, 0, PrintPhase.CANCELLED.displayName))
                return PrintResult.Cancelled(job.jobId)
            }
            onProgress(PrintProgress(job.jobId, phase, percent, message))
            if (!sleepInterruptibly(stepDelayMs, isCancelled)) {
                recordLog(job, PrintPhase.CANCELLED, "Người dùng đã hủy lệnh in")
                onProgress(PrintProgress(job.jobId, PrintPhase.CANCELLED, 0, PrintPhase.CANCELLED.displayName))
                return PrintResult.Cancelled(job.jobId)
            }

            // Kiểm tra nếu Admin đổi trạng thái lỗi giữa chừng
            val liveStatus = getStatus()
            if (!liveStatus.isReady) {
                val errMsg = "Sự cố khi đang in: ${liveStatus.displayName}."
                recordLog(job, PrintPhase.FAILED, errMsg)
                onProgress(PrintProgress(job.jobId, PrintPhase.FAILED, percent, errMsg))
                return PrintResult.Failure(job.jobId, liveStatus, errMsg)
            }
        }

        if (isCancelled()) {
            recordLog(job, PrintPhase.CANCELLED, "Người dùng đã hủy lệnh in")
            onProgress(PrintProgress(job.jobId, PrintPhase.CANCELLED, 0, PrintPhase.CANCELLED.displayName))
            return PrintResult.Cancelled(job.jobId)
        }

        val completedAt = clock()
        synchronized(lock) {
            totalJobsCompleted += 1
            totalPagesPrinted += totalPages
        }
        recordLog(job, PrintPhase.COMPLETED, null)
        onProgress(
            PrintProgress(
                jobId = job.jobId,
                phase = PrintPhase.COMPLETED,
                progressPercent = 100,
                message = "Hoàn tất mô phỏng in $totalPages trang A4."
            )
        )
        return PrintResult.Success(job.jobId, totalPages, completedAt)
    }

    private fun statusToMessage(status: PrinterStatus): String {
        return when (status) {
            PrinterStatus.OFFLINE -> "Máy in đang ngoại tuyến. Vui lòng kiểm tra kết nối."
            PrinterStatus.BUSY -> "Máy in đang bận xử lý lệnh khác. Vui lòng thử lại sau."
            PrinterStatus.OUT_OF_PAPER -> "Máy in đã hết giấy. Vui lòng liên hệ nhân viên hỗ trợ."
            PrinterStatus.PAPER_JAM -> "Máy in bị kẹt giấy. Vui lòng liên hệ nhân viên hỗ trợ."
            PrinterStatus.NO_DEVICE -> "Chưa phát hiện máy in USB kết nối với Kiosk."
            PrinterStatus.PERMISSION_REQUIRED -> "Chưa được cấp quyền truy cập máy in USB."
            PrinterStatus.DISCONNECTED -> "Mất kết nối USB với máy in. Vui lòng kiểm tra cáp."
            PrinterStatus.TIMEOUT -> "Hết thời gian chờ phản hồi từ máy in."
            PrinterStatus.READY -> ""
        }
    }

    private fun recordLog(job: PrintJob, finalPhase: PrintPhase, errorSummary: String?) {
        val entry = PrintLogEntry(
            jobId = job.jobId,
            timestampMs = clock(),
            pageCount = job.pageCount,
            copies = job.copies,
            printerMode = modeName,
            finalPhase = finalPhase,
            isTestPage = job.isTestPage,
            errorSummary = errorSummary
        )
        synchronized(lock) {
            operationLogs.addFirst(entry)
            while (operationLogs.size > maxLogEntries) {
                operationLogs.removeLast()
            }
        }
    }

    private fun sleepInterruptibly(delayMs: Long, isCancelled: () -> Boolean): Boolean {
        if (delayMs <= 0L) return !isCancelled()
        val chunkMs = 50L
        var elapsed = 0L
        while (elapsed < delayMs) {
            if (isCancelled()) return false
            val wait = minOf(chunkMs, delayMs - elapsed)
            try {
                Thread.sleep(wait)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
            elapsed += wait
        }
        return !isCancelled()
    }
}
