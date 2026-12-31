package com.example.testcamera.print

import android.content.Context
import com.example.testcamera.data.Student
import com.example.testcamera.data.TranscriptEntry
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Kết quả chuẩn bị bản xem trước PDF.
 */
sealed class PreparedPrintOutput {
    data class Ready(
        val document: TranscriptPrintDocument,
        val pdfFile: File
    ) : PreparedPrintOutput()

    data object EmptyTranscript : PreparedPrintOutput()
}

/**
 * Điều phối xây dựng tài liệu, render PDF A4 vào cache nội bộ, và gửi lệnh tới [PrinterProvider].
 * Đảm bảo không xóa file PDF khi tác vụ in vẫn đang chạy trên luồng nền (tránh race condition với máy in USB).
 */
object TranscriptPrintService {

    private val printExecutor = Executors.newSingleThreadExecutor()
    private val fileLock = Any()
    private val inFlightFiles = mutableSetOf<String>()
    private val deferredDeleteFiles = mutableSetOf<String>()
    private val jobTokenGenerator = AtomicLong(0L)

    @Volatile
    private var activeCancelFlag: AtomicBoolean? = null

    @Volatile
    private var activeJobToken: Long = 0L

    fun preparePreview(
        context: Context,
        student: Student,
        allEntries: List<TranscriptEntry>,
        semesterFilter: String?,
        previousFile: File? = null
    ): PreparedPrintOutput {
        val printer = PrinterProvider.getActivePrinter()
        val initialDoc = TranscriptDocumentBuilder.build(
            student = student,
            allEntries = allEntries,
            semesterFilter = semesterFilter,
            isVirtualMode = printer.isVirtual
        ) ?: return PreparedPrintOutput.EmptyTranscript

        val generated = TranscriptPdfGenerator.generateTranscriptPdf(context, initialDoc)
        val finalDoc = initialDoc.copy(
            pages = generated.rowPages,
            totalPdfPages = generated.pageCount
        )
        if (previousFile != null && previousFile.absolutePath != generated.file.absolutePath) {
            requestDeleteFile(previousFile)
        }
        return PreparedPrintOutput.Ready(finalDoc, generated.file)
    }

    /**
     * Gửi lệnh in bất đồng bộ trên luồng nền đơn để tránh chặn UI và giữ thứ tự FIFO.
     * Trả về cặp `(jobId, jobToken)` để caller lọc callback cũ nếu người dùng gửi lệnh mới.
     */
    fun submitPrintJob(
        document: TranscriptPrintDocument,
        pdfFile: File,
        copies: Int,
        onProgress: (PrintProgress) -> Unit,
        onComplete: (PrintResult) -> Unit
    ): String {
        cancelActiveJob()
        val cancelFlag = AtomicBoolean(false)
        val token = jobTokenGenerator.incrementAndGet()
        activeCancelFlag = cancelFlag
        activeJobToken = token

        // Chụp snapshot máy in ngay tại thời điểm submit để khớp với trạng thái watermark/chế độ.
        val printer = PrinterProvider.getActivePrinter()
        val clampedCopies = TranscriptDocumentBuilder.clampCopies(copies)
        val job = PrintJob(
            jobId = document.jobCode,
            pdfFilePath = pdfFile.absolutePath,
            pageCount = document.totalPdfPages.coerceAtLeast(1),
            copies = clampedCopies,
            semesterLabel = document.semesterLabel,
            createdAtMs = document.generatedAtMs,
            isTestPage = false
        )

        printExecutor.execute {
            val filePath = pdfFile.absolutePath
            val deletedBeforeStart = synchronized(fileLock) {
                if (filePath in deferredDeleteFiles) {
                    true
                } else {
                    inFlightFiles.add(filePath)
                    false
                }
            }

            if (deletedBeforeStart || cancelFlag.get()) {
                synchronized(fileLock) {
                    inFlightFiles.remove(filePath)
                    if (deferredDeleteFiles.remove(filePath)) {
                        TranscriptPdfGenerator.cleanupJobFile(pdfFile)
                    }
                }
                if (activeJobToken == token) {
                    activeCancelFlag = null
                }
                if (activeJobToken == token) {
                    onProgress(PrintProgress(job.jobId, PrintPhase.CANCELLED, 0, PrintPhase.CANCELLED.displayName))
                    onComplete(PrintResult.Cancelled(job.jobId))
                }
                return@execute
            }

            try {
                val result = printer.print(
                    job = job,
                    onProgress = { progress ->
                        if (activeJobToken == token) {
                            onProgress(progress)
                        }
                    },
                    isCancelled = { cancelFlag.get() }
                )
                if (activeJobToken == token) {
                    activeCancelFlag = null
                    onComplete(result)
                }
            } finally {
                val shouldDelete = synchronized(fileLock) {
                    inFlightFiles.remove(filePath)
                    deferredDeleteFiles.remove(filePath)
                }
                if (shouldDelete) {
                    TranscriptPdfGenerator.cleanupJobFile(pdfFile)
                }
            }
        }
        return job.jobId
    }

    /**
     * Chạy lệnh in trang thử tổng hợp từ màn hình Admin (không có dữ liệu sinh viên).
     */
    fun submitTestPage(
        context: Context,
        onProgress: (PrintProgress) -> Unit,
        onComplete: (PrintResult) -> Unit
    ) {
        cancelActiveJob()
        val cancelFlag = AtomicBoolean(false)
        val token = jobTokenGenerator.incrementAndGet()
        activeCancelFlag = cancelFlag
        activeJobToken = token

        val nowMs = System.currentTimeMillis()
        val jobCode = TranscriptDocumentBuilder.generateJobCode(nowMs)
        val printer = PrinterProvider.getActivePrinter()
        val appContext = context.applicationContext

        printExecutor.execute {
            if (cancelFlag.get()) {
                if (activeJobToken == token) {
                    activeCancelFlag = null
                    onComplete(PrintResult.Cancelled(jobCode))
                }
                return@execute
            }

            val tempFile = TranscriptPdfGenerator.generateTestPagePdf(
                context = appContext,
                jobCode = jobCode,
                printerMode = printer.modeName,
                isVirtual = printer.isVirtual,
                nowMs = nowMs
            )
            try {
                val job = PrintJob(
                    jobId = jobCode,
                    pdfFilePath = tempFile.absolutePath,
                    pageCount = 1,
                    copies = 1,
                    semesterLabel = "Trang in thử",
                    createdAtMs = nowMs,
                    isTestPage = true
                )
                val result = printer.print(
                    job = job,
                    onProgress = { progress ->
                        if (activeJobToken == token) {
                            onProgress(progress)
                        }
                    },
                    isCancelled = { cancelFlag.get() }
                )
                if (activeJobToken == token) {
                    activeCancelFlag = null
                    onComplete(result)
                }
            } finally {
                TranscriptPdfGenerator.cleanupJobFile(tempFile)
            }
        }
    }

    fun cancelActiveJob() {
        activeCancelFlag?.set(true)
    }

    /**
     * Xóa an toàn một file PDF: nếu đang được tác vụ in đọc trên luồng nền, đánh dấu hoãn xóa
     * cho tới khối `finally` của tác vụ đó.
     */
    fun requestDeleteFile(file: File?) {
        if (file == null) return
        val path = file.absolutePath
        val deleteNow = synchronized(fileLock) {
            if (path in inFlightFiles) {
                deferredDeleteFiles.add(path)
                false
            } else {
                deferredDeleteFiles.remove(path)
                true
            }
        }
        if (deleteNow) {
            TranscriptPdfGenerator.cleanupJobFile(file)
        }
    }

    fun cleanupAllTempFiles(context: Context) {
        cancelActiveJob()
        val files = TranscriptPdfGenerator.listJobFiles(context)
        files.forEach { file ->
            requestDeleteFile(file)
        }
    }
}
