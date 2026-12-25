package com.ermao.library.shared.core.network

import com.ermao.library.shared.modules.auth.application.certificateRejected
import com.ermao.library.shared.modules.auth.application.loginReason
import java.io.EOFException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoginTransportTest {
    @Test
    fun onlyVerifiedCertificateErrorsOfferTrustConfirmation() {
        val interrupted = SSLHandshakeException("closed").apply { initCause(EOFException()) }
        val invalidCertificate = SSLHandshakeException("invalid").apply { initCause(CertificateException()) }
        assertTrue(mapTransportError(invalidCertificate).certificateRejected())
        assertTrue(mapTransportError(SSLPeerUnverifiedException("host")).certificateRejected())
        assertFalse(mapTransportError(interrupted).certificateRejected())
        assertEquals("CONNECTION_FAILED", mapTransportError(interrupted).loginReason())
        for (error in listOf(SSLProtocolException("protocol"), SSLHandshakeException("unknown"))) {
            assertFalse(mapTransportError(error).certificateRejected())
            assertEquals("TLS_FAILURE", mapTransportError(error).loginReason())
        }
    }
}
