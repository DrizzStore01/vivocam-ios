package com.vivocam.ios

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.TimeUnit

data class QrResult(
    val rawValue: String,
    val isUrl: Boolean,
    val label: String
)

/**
 * Offline AI QR / Barcode Live Scanner powered by Google ML Kit.
 * Runs throttled on background frames and surfaces an iPhone-style yellow action pill.
 */
object QrScanner {
    private val scanner by lazy {
        val opts = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE, Barcode.FORMAT_AZTEC, Barcode.FORMAT_DATA_MATRIX)
            .build()
        BarcodeScanning.getClient(opts)
    }

    fun scanI420(i420: ByteArray, w: Int, h: Int, rotation: Int): QrResult? {
        val ySize = w * h
        val uvSize = (w / 2) * (h / 2)
        if (w < 64 || h < 64 || i420.size < ySize + uvSize * 2) return null
        return try {
            // Convert I420 -> NV21 (interleaved V, U) for ML Kit InputImage
            val nv21 = ByteArray(ySize + uvSize * 2)
            System.arraycopy(i420, 0, nv21, 0, ySize)
            val uOff = ySize
            val vOff = ySize + uvSize
            var dst = ySize
            for (i in 0 until uvSize) {
                nv21[dst++] = i420[vOff + i]
                nv21[dst++] = i420[uOff + i]
            }

            val img = InputImage.fromByteArray(nv21, w, h, rotation, InputImage.IMAGE_FORMAT_NV21)
            val barcodes = Tasks.await(scanner.process(img), 450, TimeUnit.MILLISECONDS)
            val first = barcodes.firstOrNull() ?: return null
            val raw = first.rawValue?.trim() ?: return null
            if (raw.isEmpty()) return null
            val isUrl = first.valueType == Barcode.TYPE_URL ||
                raw.startsWith("http://", ignoreCase = true) ||
                raw.startsWith("https://", ignoreCase = true)
            val preview = if (raw.length > 26) raw.take(24) + "…" else raw
            val label = if (isUrl) "🔗 $preview" else "📋 $preview"
            QrResult(raw, isUrl, label)
        } catch (_: Throwable) {
            null
        }
    }
}
