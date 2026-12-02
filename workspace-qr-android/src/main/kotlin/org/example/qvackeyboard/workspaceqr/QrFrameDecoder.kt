package org.example.qvackeyboard.workspaceqr

import androidx.camera.core.ImageProxy
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer
import kotlin.math.sqrt

/** Preserve individual QR modules in a dense desktop code, including when a
 * camera negotiates a larger frame than requested. Only luminance is copied. */
internal object QrFrameDecoder {
    private const val MAX_PIXELS = 2_100_000
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true)

    fun decode(frame: ImageProxy): String? {
        val crop = frame.cropRect
        if (crop.left < 0 || crop.top < 0 || crop.right > frame.width || crop.bottom > frame.height) return null
        val plane = frame.planes.firstOrNull() ?: return null
        return decodePlane(plane.buffer, plane.rowStride, plane.pixelStride,
            crop.left, crop.top, crop.width(), crop.height())
    }

    internal fun decodePlane(buffer: ByteBuffer, rowStride: Int, pixelStride: Int,
        left: Int, top: Int, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0 || left < 0 || top < 0 || rowStride <= 0 || pixelStride <= 0) return null
        val area = width.toLong() * height
        val scale = if (area > MAX_PIXELS) sqrt(MAX_PIXELS.toDouble() / area) else 1.0
        val cols = (width * scale).toInt().coerceAtLeast(1)
        val rows = (height * scale).toInt().coerceAtLeast(1)
        val first = buffer.position().toLong() + (top.toLong() + (height - rows) / 2) * rowStride +
            (left.toLong() + (width - cols) / 2) * pixelStride
        val last = first + (rows - 1L) * rowStride + (cols - 1L) * pixelStride
        if (first < 0 || last < first || last >= buffer.limit() || cols.toLong() * rows > MAX_PIXELS) return null
        val source = buffer.duplicate()
        val y = ByteArray(cols * rows)
        for (row in 0 until rows) {
            val start = (first + row.toLong() * rowStride).toInt()
            if (pixelStride == 1) {
                source.position(start)
                source.get(y, row * cols, cols)
            } else for (column in 0 until cols) y[row * cols + column] = source.get(start + column * pixelStride)
        }
        return decodeLuminance(y, cols, rows)
    }

    fun decodeLuminance(y: ByteArray, width: Int, height: Int): String? {
        val source = PlanarYUVLuminanceSource(y, width, height, 0, 0, width, height, false)
        fun attempt(input: LuminanceSource) = try { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(input)), hints).text }
        catch (_: ReaderException) { null }
        return attempt(source) ?: attempt(source.invert())
    }
}
