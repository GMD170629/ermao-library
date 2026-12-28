package com.ermao.library.features.reader.infrastructure

import com.ermao.library.design.GeneratedDesignTokens
import com.ermao.library.shared.modules.reader.domain.ReaderSafetyResourceRole
import com.ermao.library.shared.modules.reader.domain.ReaderSafetyPolicy
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class EpubContentSecurityPolicyTest {
    @Test
    fun archiveResourceRoleUsesExplicitControlAndReadingOrderFactsInsteadOfParserPhaseOrMime() {
        val roles = EpubContentSecurityPolicy.ArchiveResourceRoleResolver()

        roles.observeParserAccess("OPS/package.bin")
        assertEquals(
            ReaderSafetyResourceRole.OPTIONAL_RESOURCE,
            roles.roleFor("OPS/package.bin"),
        )
        roles.markControlDocument("OPS/package.bin")
        roles.markReadingOrder(listOf("OPS/chapter.bin"))

        assertEquals(
            ReaderSafetyResourceRole.CONTROL_DOCUMENT,
            roles.roleFor("OPS/package.bin"),
        )
        assertEquals(
            ReaderSafetyResourceRole.READING_ORDER,
            roles.roleFor("OPS/chapter.bin"),
        )
        assertEquals(
            ReaderSafetyResourceRole.OPTIONAL_RESOURCE,
            roles.roleFor("OPS/image.bin"),
        )
    }

    @Test
    fun packageControlRoleComesFromProtectedContainerReference() {
        val roles = EpubContentSecurityPolicy.ArchiveResourceRoleResolver()

        roles.markContainerRootFiles(
            """
                <!-- <rootfile full-path="fake.opf"/> -->
                <container><rootfiles>
                  <rootfile full-path="OPS/package.bin"/>
                </rootfiles></container>
            """.trimIndent(),
        )

        assertEquals(
            ReaderSafetyResourceRole.CONTROL_DOCUMENT,
            roles.roleFor("OPS/package.bin"),
        )
        assertEquals(
            ReaderSafetyResourceRole.OPTIONAL_RESOURCE,
            roles.roleFor("fake.opf"),
        )
    }


    @Test
    fun permitsOnlyBundledReaderFontPathsWithoutUsingAnInvalidCspHostname() {
        val decorated = EpubContentSecurityPolicy.decorateHtml(
            "<html><head></head><body><p>Text</p></body></html>".encodeToByteArray(),
        ).decodeToString()
        assertTrue(decorated.contains("https://*/fonts/reader/"))
        assertTrue(!decorated.contains("https://readium_assets/fonts/reader/"))
        assertTrue(!decorated.contains("font-src *"))
        assertTrue(!decorated.contains("font-src https:"))
    }

    @Test
    fun generatedReaderThemeAdapterClearsAuthoredBackgroundsAndMapsSemanticLinks() {
        val decorated = EpubContentSecurityPolicy.decorateHtml(
            "<html><head></head><body><p>Text</p></body></html>".encodeToByteArray(),
        ).decodeToString()

        assertTrue(decorated.contains("data-shuku-reader-theme-adapter=\"v1\""))
        assertTrue(decorated.contains("background-image: none !important"))
        assertTrue(decorated.contains(":root.readium-sepia-on"))
        assertTrue(decorated.contains(":root.readium-night-on"))
        assertTrue(decorated.contains(GeneratedDesignTokens.Reader.Day.Link))
        assertTrue(decorated.contains(GeneratedDesignTokens.Reader.Warm.Link))
        assertTrue(decorated.contains(GeneratedDesignTokens.Reader.Green.Link))
        assertTrue(decorated.contains(GeneratedDesignTokens.Reader.Night.Link))
    }

    @Test
    fun legacyMobiNamespacesAreBoundBeforeStrictXmlValidation() {
        val body = "<p id=\"one\">原文</p><mbp:pagebreak/><p id=\"two\">Next</p>"
        val source = "<html><head></head><body>$body</body></html>"
        val decorated = EpubContentSecurityPolicy.decorateMobiHtml(source.encodeToByteArray()).decodeToString()
        assertEquals(body, decorated.substringAfter("<body>").substringBefore("</body>"))
        assertTrue(decorated.contains("xmlns=\"http://www.w3.org/1999/xhtml\""))
        assertTrue(decorated.contains("xmlns:mbp="))
        assertEquals("Next", EpubContentSecurityPolicy.locatorBodyProjection(decorated.encodeToByteArray()).last()["text"])
    }

    @Test
    fun mobiRendererReceivesStandaloneXmlWithoutAnEntityDictionary() {
        val source = """<html><head><title>A&nbsp;B</title></head>
            <body><p id="one" title="&copy;">甲&nbsp;乙 &amp;nbsp; &#160;</p>
            <p><![CDATA[&nbsp;]]></p></body></html>"""
        val bytes = EpubContentSecurityPolicy.decorateMobiHtml(source.encodeToByteArray())
        // Parse the final renderer bytes directly. Another pass through the facade would hide the defect.
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(bytes.inputStream())
        assertEquals("A\u00a0B", document.getElementsByTagName("title").item(0).textContent)
        val paragraphs = document.getElementsByTagName("p")
        assertEquals("©", paragraphs.item(0).attributes.getNamedItem("title").nodeValue)
        assertEquals("甲\u00a0乙 &nbsp; \u00a0", paragraphs.item(0).textContent)
        assertEquals("&nbsp;", paragraphs.item(1).textContent)
    }

    @Test
    fun locatorProjectionMatchesV5GoldenSemantics() {
        val markup = checkNotNull(javaClass.getResource("/normalization-v5/chapter.xhtml"))
            .readText()

        assertEquals(
            listOf(
                mapOf("path" to "/body[1]", "localName" to "body"),
                mapOf("path" to "/body[1]/h1[1]", "localName" to "h1", "id" to "chapter-title", "text" to "天地玄黄"),
            ),
            EpubContentSecurityPolicy.locatorBodyProjection(markup.encodeToByteArray()),
        )
    }

    @Test
    fun sanitizesAuthorMarkupBeforeDecoratingHead() {
        val input = """
            <html><head>
              <meta http-equiv="refresh" content="0;https://attacker.invalid" />
              <link rel="stylesheet" href="https://attacker.invalid/style.css" />
              <script>fetch('https://attacker.invalid/data')</script>
              <style>.hero { background: url(https://attacker.invalid/image.png); }</style>
            </head><body onload="steal()">
              <iframe src="https://attacker.invalid/frame"></iframe>
              <img src="https://attacker.invalid/pixel.png" />
              <a id="safe" href="https://example.com">Safe link</a>
              <a id="danger" href="javascript:steal()">Dangerous link</a>
            </body></html>
        """.trimIndent()

        val output = EpubContentSecurityPolicy.decorateHtml(input.toByteArray()).toString(Charsets.UTF_8)

        assertTrue(!output.contains("<script"))
        assertTrue(!output.contains("<iframe"))
        assertTrue(!output.contains("onload="))
        assertTrue(!output.contains("javascript:"))
        assertTrue(output.contains("href=\"https://example.com\""))
        assertTrue(output.contains("data-shuku-safety-policy-version=\"${ReaderSafetyPolicy.policyVersion}\""))
        assertTrue(output.contains("script-src https://*/readium/scripts/readium-reflowable.js"))
        assertTrue(!output.contains("http-equiv=\"refresh\""))
    }

    @Test
    fun standardEpubDoctypeAndNonbreakingSpaceRemainReadable() {
        val markup = """<?xml version="1.0"?>
            <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0 Strict//EN"
              "http://www.w3.org/TR/xhtml1/DTD/xhtml1-strict.dtd">
            <html xmlns="http://www.w3.org/1999/xhtml"><head><title>EPUB</title></head>
            <body><h1 id="chapter">Chapter&nbsp;One</h1></body></html>
        """.trimIndent()

        val projection = EpubContentSecurityPolicy.locatorBodyProjection(markup.encodeToByteArray())
        val decorated = EpubContentSecurityPolicy.decorateHtml(markup.encodeToByteArray()).decodeToString()

        assertEquals("Chapter One", projection.last()["text"])
        assertTrue(!decorated.contains("<!DOCTYPE"))
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(decorated.byteInputStream())
        assertEquals("Chapter\u00a0One", document.getElementsByTagName("h1").item(0).textContent)
    }

    @Test
    fun acceptsWhitespaceBeforeXmlAndDeclaredChineseChapterEncoding() {
        val source = " \r\n<?xml version=\"1.0\" encoding=\"gb18030\"?>" +
            "<html><head><title>目录</title></head><body><p>阅读测试</p></body></html>"
        val bytes = source.toByteArray(charset("GB18030"))
        val decorated = EpubContentSecurityPolicy.decorateHtml(bytes).decodeToString()
        assertTrue(decorated.startsWith("<?xml version=\"1.0\" encoding=\"utf-8\"?>"))
        assertTrue(decorated.contains("<p>阅读测试</p>"))
        assertTrue(decorated.contains("Content-Security-Policy"))
        assertEquals("阅读测试", EpubContentSecurityPolicy.locatorBodyProjection(bytes).last()["text"])
    }

    @Test
    fun selfClosingHeadReceivesTheSameReaderDecoration() {
        val source = "<html><head/><body><p>Body</p></body></html>"
        val decorated = EpubContentSecurityPolicy.decorateHtml(source.encodeToByteArray()).decodeToString()
        assertTrue(decorated.substringAfter("<head>").substringBefore("</head>").contains("Content-Security-Policy"))
        assertEquals("Body", EpubContentSecurityPolicy.locatorBodyProjection(decorated.encodeToByteArray()).last()["text"])
    }

    @Test
    fun recoversUnclosedTagsWithoutActiveContent() {
        val source = checkNotNull(javaClass.getResource("/normalization-v5/recoverable.xhtml")).readBytes()
        val bytes = EpubContentSecurityPolicy.decorateHtml(source)
        val html = bytes.decodeToString()
        assertTrue(html.contains("Content-Security-Policy"))
        assertTrue(!html.contains("reader-safety.invalid"))
        assertTrue(!html.contains("authored-script"))
        assertTrue(!html.contains("onerror="))
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(bytes.inputStream())
        assertEquals(1, document.getElementsByTagName("br").length)
        assertTrue(document.getElementsByTagName("p").item(0).textContent.contains("末章可读"))
    }

    @Test
    fun recoversMissingHeadAndUnclosedParagraphWithoutBlankFallback() {
        for (source in listOf(
            "<html><body><p>Text</p></body></html>",
            "<html><head></head><body><p>Text</body></html>",
        )) {
            val output = EpubContentSecurityPolicy.decorateHtml(source.encodeToByteArray()).decodeToString()
            assertTrue(output.contains("<p>Text</p>"))
            assertTrue(output.contains("Content-Security-Policy"))
        }
        val prepared = EpubContentSecurityPolicy.decorateHtml(
            """<!DOCTYPE html SYSTEM "https://attacker.invalid/book.dtd">
                <html><head></head><body><p>Text</p></body></html>
            """.trimIndent().toByteArray(),
        ).decodeToString()
        assertTrue(!prepared.contains("<!DOCTYPE"))
        assertTrue(prepared.contains("<p>Text</p>"))
    }

    @Test
    fun fakeHeadInsideCommentAndCdataCannotCaptureSecurityDecoration() {
        val markup = """<?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
            <!-- <head><script>fake()</script></head> -->
            <head><title>Real</title></head>
            <body><script><![CDATA["<head>fake</head>"]]></script><p>Body</p></body>
            </html>
        """.trimIndent()

        val decorated = EpubContentSecurityPolicy.decorateHtml(markup.encodeToByteArray()).decodeToString()
        val profileIndex = decorated.indexOf(
            "data-shuku-safety-policy-version=\"${ReaderSafetyPolicy.policyVersion}\"",
        )

        assertTrue(profileIndex > decorated.indexOf("<!-- <head>"))
        assertTrue(profileIndex < decorated.indexOf("<title>Real</title>"))
        assertTrue(!decorated.contains("<![CDATA[\"<head>fake</head>\"]]>"))
    }

}
