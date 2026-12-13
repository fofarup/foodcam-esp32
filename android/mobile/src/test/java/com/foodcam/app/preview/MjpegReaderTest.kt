/** MJPEG 流边界测试：多帧、大小限制、截断、恶意头部和 JPEG 完整性。 */
package com.foodcam.app.preview

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class MjpegReaderTest {
    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 1, 2, 0xff.toByte(), 0xd9.toByte())
    private fun packet(header: String = "Content-Type: image/jpeg\r\nContent-Length: ${jpeg.size}", data: ByteArray = jpeg) =
        ("--foodcam-frame\r\n$header\r\n\r\n").toByteArray() + data + "\r\n".toByteArray()
    @Test fun readsIndependentFramesAcrossNetworkChunks() {
        val stream = object : ByteArrayInputStream(packet() + packet()) {
            override fun read(buffer: ByteArray, offset: Int, count: Int) = super.read(buffer, offset, minOf(count, 2))
        }
        val reader = MjpegReader(stream)
        assertArrayEquals(jpeg, reader.nextFrame())
        assertArrayEquals(jpeg, reader.nextFrame())
    }
    private fun rejected(bytes: ByteArray) {
        try { MjpegReader(ByteArrayInputStream(bytes)).nextFrame(); fail("Malformed stream was accepted") }
        catch (_: IOException) { }
    }
    @Test fun rejectsMissingOrOversizedLengths() {
        rejected(packet("Content-Type: image/jpeg"))
        rejected(packet("Content-Type: image/jpeg\r\nContent-Length: ${MjpegReader.MAX_FRAME + 1}"))
        rejected(packet("Content-Type: image/jpeg\r\nContent-Length: -1"))
        rejected(packet("Content-Type: image/jpeg\r\nContent-Length: 6\r\nContent-Length: 6"))
    }
    @Test fun rejectsTruncatedOrCorruptImage() {
        rejected(packet().copyOf(60))
        rejected(packet(data = byteArrayOf(1, 2, 3, 4, 5, 6)))
        rejected(packet("Content-Type: text/html\r\nContent-Length: 6"))
    }
    @Test fun refusesUnboundedHeadersAndClosingBoundary() {
        rejected(("--frame\r\n" + "X".repeat(1100)).toByteArray())
        rejected(("\r\n".repeat(5000)).toByteArray())
        rejected("--foodcam-frame--\r\n".toByteArray())
    }
}
