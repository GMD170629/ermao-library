package com.ermao.library.features.auth

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InvitationCameraTest {
    @Test
    fun readsRotatedQrAfterEmptyFrameWithRowPadding() {
        val reader = QRCodeReader()
        val value = "ermao-camera-test"
        val width = 640
        val height = 480
        val stride = 672
        val data = ByteArray(stride * (height - 1) + width) { -1 }
        assertNull(reader.readFrame(data, width, height, stride))
        val qr = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 300, 300)
        for (y in 0 until qr.height) {
            for (x in 0 until qr.width) {
                if (qr[x, y]) data[(90 + x) * stride + 170 + qr.height - 1 - y] = 0
            }
        }
        assertEquals(value, reader.readFrame(data, width, height, stride))
    }
}
