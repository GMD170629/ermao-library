package com.ermao.library.shared.modules.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MobiMarkupEnvelopeTest {
    @Test
    fun legacyMobiGetsXhtmlAndPageBreakNamespacesWithoutChangingBody() {
        val body = "<p id=\"chapter\">正文</p><mbp:pagebreak/><p>Next</p>"
        val source = "<html><head></head><body>$body</body></html>"
        val prepared = MobiMarkupEnvelope().prepare(source)
        assertTrue(prepared.startsWith("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:mbp="))
        assertEquals(body, prepared.substringAfter("<body>").substringBefore("</body>"))
        assertEquals(prepared, MobiMarkupEnvelope().prepare(prepared))
    }

    @Test
    fun html5PreambleKeepsItsDoctypeAndBindsOnlyTheMobiDocumentElement() {
        val envelope = MobiMarkupEnvelope()
        val content = """<head><title>Example</title></head><body><p id="p">Text</p></body></html>"""
        for (preamble in listOf("<!doctype html>", "\uFEFF<?xml version=\"1.0\"?>\n<!DOCTYPE HTML >\n")) {
            val source = preamble + """<html lang="en">""" + content
            val result = envelope.prepare(source)
            assertTrue(result.startsWith(preamble + """<html lang="en" xmlns="http://www.w3.org/1999/xhtml" xmlns:mbp="""))
            assertTrue(result.endsWith(content))
            assertEquals(result, envelope.prepare(result))
        }
        val other = "<!doctype html><html-other><html/></html-other>"
        assertEquals(other, envelope.prepare(other))
    }

    @Test
    fun declaredNamespacesAndFakeRootsAreNeverRewritten() {
        val source = """<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:mbp="urn:original"><head/><body/></html>"""
        assertEquals(source, MobiMarkupEnvelope().prepare(source))
        val fake = "<!-- <html> --><other><head/><body/></other>"
        assertEquals(fake, MobiMarkupEnvelope().prepare(fake))
    }
}
