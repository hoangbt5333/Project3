package com.example.testcamera.print

import android.content.Context
import com.example.testcamera.data.Student
import com.example.testcamera.data.TranscriptEntry
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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
 */
object TranscriptPrintService {

    private val printExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var activeCancelFlag: AtomicBoolean? = null

    fun preparePreview(
        context: Context,
        student: Student,
        allEntries: List<TranscriptEntry>,
        semesterFilter: String?,
        previousFile: File? = null
    ): PreparedPrintOutput {
        val printer = PrinterProvider.getActivePrinter()
        val document = TranscriptDocumentBuilder.build(
            student = student,
            allEntries = allEntries,
            semesterFilter = semesterFilter,
            isVirtualMode = printer.isVirtual
        ) ?: return PreparedPrintOutput.EmptyTranscript

        val pdfFile = TranscriptPdfGenerator.generateTranscriptPdf(context, document)
        if (previousFile != null && previousFile.absolutePath != pdfFile.absolutePath) {
            TranscriptPdfGenerator.cleanupJobFile(previousFile)
        }
        return PreparedPrintOutput.Ready(document, pdfFile)
    }

    /**
     * Gửi lệnh in bất đồng bộ trên luồng nền đơn để tránh chặn UI và giữ thứ tự FIFO.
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
        activeCancelFlag = cancelFlag

        val clampedCopies = TranscriptDocumentBuilder.clampCopies(copies)
        val job = PrintJob(
            jobId = document.jobCode,
            pdfFilePath = pdfFile.absolutePath,
            pageCount = document.pages.size,
            copies = clampedCopies,
            semesterLabel = document.semesterLabel,
            createdAtMs = document.generatedAtMs,
            isTestPage = false
        )

        printExecutor.execute {
            val result = PrinterProvider.getActivePrinter().print(
                job = job,
                onProgress = onProgress,
                isCancelled = { cancelFlag.get() }
            )
            if (activeCancelFlag === cancelFlag) {
                activeCancelFlag = null
            }
            onComplete(result)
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
        activeCancelFlag = cancelFlag

        val nowMs = System.currentTimeMillis()
        val jobCode = TranscriptDocumentBuilder.generateJobCode(nowMs)
        val printer = PrinterProvider.getActivePrinter()

        printExecutor.execute {
            val tempFile = TranscriptPdfGenerator.generateTestPagePdf(
                context = context.applicationContext,
                jobCode = jobCode,
                printerMode = printer.modeName,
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
                    onProgress = onProgress,
                    isCancelled = { cancelFlag.get() }
                )
                if (activeCancelFlag === cancelFlag) {
                    activeCancelFlag = null
                }
                onComplete(result)
            } finally {
                TranscriptPdfGenerator.cleanupJobFile(tempFile)
            }
        }
    }

    fun cancelActiveJob() {
        activeCancelFlag?.set(true)
    }

    fun cleanupAllTempFiles(context: Context) {
        cancelActiveJob()
        TranscriptPdfGenerator.cleanupAllJobFiles(context)
    }
}
