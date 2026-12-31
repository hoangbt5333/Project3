package com.example.testcamera.print

/**
 * Abstraction chung cho mọi loại máy in (máy in ảo PDF, máy in mạng IPP/TCP 9100,
 * máy in USB hoặc SDK native bọc qua JNI sau này).
 */
interface TranscriptPrinter {
    val modeName: String
    val isVirtual: Boolean

    fun getStatus(): PrinterStatus

    fun print(
        job: PrintJob,
        onProgress: (PrintProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): PrintResult
}

/**
 * Cung cấp máy in hiện hành cho toàn ứng dụng.
 * Khi có phần cứng vật lý, chỉ cần gọi [setActivePrinter] hoặc thay mặc định tại đây.
 */
object PrinterProvider {

    val virtualPrinter: VirtualPdfPrinter = VirtualPdfPrinter()

    @Volatile
    private var activePrinter: TranscriptPrinter = virtualPrinter

    fun getActivePrinter(): TranscriptPrinter = activePrinter

    fun setActivePrinter(printer: TranscriptPrinter) {
        activePrinter = printer
    }

    fun resetToVirtual() {
        activePrinter = virtualPrinter
    }
}
