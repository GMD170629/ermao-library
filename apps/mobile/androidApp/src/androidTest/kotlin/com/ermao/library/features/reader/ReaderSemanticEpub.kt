package com.ermao.library.features.reader

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal const val READER_TEST_ILLUSTRATION = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="

/** Keep the real EPUB package, including its original spine and compression rules. */
internal fun InputStream.withReaderSemantics(illustrated: Boolean = false, noteParagraphs: Boolean = false): InputStream {
    val noteText = if (noteParagraphs) {
        """<section id="sample"><p id="note-start">前文第一行。</p><p id="note-short">短句。</p>""" +
            """<p id="note-middle">又一行文字。</p><p id="note-end">最后一行。后文</p></section>"""
    } else ""
    val picture = if (!illustrated) "" else """<img id="picture" style="width:96px;height:96px" src="picture.png"/>"""
    val out = ByteArrayOutputStream()
    ZipInputStream(this).use { input ->
        ZipOutputStream(out).use { result ->
            while (true) {
                val item = input.nextEntry ?: break
                if (illustrated && item.name == "OEBPS/content.opf") {
                    val manifest = input.readBytes().decodeToString().replace(
                        "</manifest>",
                        """<item id="picture" href="picture.png" media-type="image/png"/></manifest>""",
                    )
                    result.putNextEntry(ZipEntry(item.name))
                    result.write(manifest.encodeToByteArray())
                    result.closeEntry()
                    result.putNextEntry(ZipEntry("OEBPS/picture.png"))
                    result.write(android.util.Base64.decode(READER_TEST_ILLUSTRATION, android.util.Base64.DEFAULT))
                    result.closeEntry()
                    input.closeEntry()
                    continue
                }
                val body = when (item.name) {
                    "OEBPS/nav.xhtml" -> """
                        <nav epub:type="toc"><ol>
                        <li><a href="chapter1.xhtml">第一章</a><ol>
                        <li><a href="chapter1.xhtml#start">第一节</a></li>
                        <li><a href="chapter1.xhtml#part">第二节</a></li>
                        </ol></li><li><a href="chapter2.xhtml">第二章</a></li>
                        </ol></nav>
                        <nav epub:type="page-list"><ol><li><a href="chapter1.xhtml#part">24</a></li></ol></nav>
                        <nav epub:type="landmarks"><ol><li><a epub:type="bodymatter" href="chapter1.xhtml#start">正文</a></li></ol></nav>
                        <nav epub:type="loi"><ol><li><a href="chapter1.xhtml#part">山水</a></li></ol></nav>
                        <nav epub:type="lot"><ol><li><a href="chapter1.xhtml#part">年表</a></li></ol></nav>
                        <nav epub:type="loa"><ol><li><a href="chapter1.xhtml#part">音频</a></li></ol></nav>
                        <nav epub:type="lov"><ol><li><a href="chapter1.xhtml#part">视频</a></li></ol></nav>
                    """
                    "OEBPS/chapter1.xhtml" -> """
                        <h1 id="start">第一节</h1>$picture
                        $noteText
                        <p id="lead" style="text-indent:2em">　　春天来了，树叶又绿了。</p>
                        <p id="plain" style="text-indent:0">雨后 The sky is blue. 天空放晴了。</p>
                        <p><ruby>春<rt>chūn</rt></ruby><a id="ref" href="chapter2.xhtml#n1" epub:type="noteref">查看注释</a></p>
                        <blockquote><p id="verse">　　春眠不觉晓。</p></blockquote>
                        ${(1..80).joinToString("") { "<p>第${it}行。山路蜿蜒，小雨过后，叶片碧绿，河水清澈。</p>" }}
                        <h2 id="part">第二节</h2>
                        ${(81..116).joinToString("") { "<p>第${it}行。短笛声远，溪水潺潺。</p>" }}
                    """
                    "OEBPS/chapter2.xhtml" -> """
                        <h1>第二章</h1>
                        <aside epub:type="footnote" id="n1"><p>注释内容。<a href="chapter1.xhtml#part">参见第二节</a></p></aside>
                    """
                    else -> null
                }
                if (body == null) {
                    result.putNextEntry(if (item.method == ZipEntry.STORED) item else ZipEntry(item.name))
                    input.copyTo(result)
                } else {
                    result.putNextEntry(ZipEntry(item.name))
                    result.write(("""
                        <?xml version="1.0" encoding="UTF-8"?>
                        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                        <head><title>阅读测试</title></head>
                        <body>$body</body></html>
                    """).trim().toByteArray())
                }
                result.closeEntry()
                input.closeEntry()
            }
        }
    }
    return out.toByteArray().inputStream()
}
