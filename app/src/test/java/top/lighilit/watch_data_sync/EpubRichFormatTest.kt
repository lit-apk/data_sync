package top.lighilit.watch_data_sync

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubRichFormatTest {
    @Test
    fun extractsTextInSpineOrder() {
        val epub = buildEpub(
            manifest = mapOf(
                "ch1" to "text/ch1.xhtml",
                "ch2" to "text/ch2.xhtml"
            ),
            spine = listOf("ch1", "ch2"),
            chapters = mapOf(
                "OEBPS/text/ch1.xhtml" to
                    "<html><head><title>ignored</title></head><body><h1>Chapter One</h1>" +
                    "<p>Hello &amp; welcome.</p><p>Second line.</p></body></html>",
                "OEBPS/text/ch2.xhtml" to
                    "<html><body><p>Next chapter.</p></body></html>"
            )
        )

        val text = EpubRichFormat.readText(ByteArrayInputStream(epub), "<string>")

        assertEquals(
            "Chapter One\n\nHello & welcome.\n\nSecond line.\n\nNext chapter.",
            text
        )
    }

    @Test
    fun streamsEpubTextWithoutSplittingMarkup() {
        val epub = buildEpub(
            manifest = mapOf("ch1" to "text/ch1.xhtml"),
            spine = listOf("ch1"),
            chapters = mapOf(
                "OEBPS/text/ch1.xhtml" to
                    "<html><body><p>Alpha &amp; beta.</p><p>Gamma.</p></body></html>"
            )
        )
        val source = EpubRichFormat.source { ByteArrayInputStream(epub) }

        assertEquals(SourcePart("Alpha &", 7, false), source.readPart(0, 7))
        assertEquals(SourcePart(" beta.", 13, false), source.readPart(7, 6))
        assertEquals(SourcePart("\n\nGamma.\n\n", 23, true), source.readPart(13, 20))
    }

    @Test
    fun indentedAndNestedBlocksDoNotAddExtraBlankLines() {
        val text = epubSnippetToText("""
            <div>
              xx
            </div>

            <div>
              <p>yy</p>
            </div>
        """)

        assertEquals("xx\n\nyy\n\n", text)
    }

    @Test
    fun nbspIndentedBlocksDoNotAddExtraBlankLines() {
        val text = epubSnippetToText("""
            <div>
              &nbsp; &nbsp; xx
            </div>

            <div>
              &nbsp; &nbsp; xx
            </div>
        """)

        // &nbsp; indentation is kept as spaces; no extra blank lines between the blocks.
        assertEquals("    xx\n\n    xx\n\n", text)
    }

    @Test
    fun brBetweenBlocksDoesNotAddAThirdNewline() {
        val text = epubSnippetToText("""
              <div>
                &nbsp; &nbsp; xx
              </div>

            <br/>

              <div>
                &nbsp; &nbsp; xx<br/>yy
              </div>
        """)

        // One blank line between blocks; a <br> inside text still breaks the line.
        assertEquals("    xx\n\n    xx\nyy\n\n", text)
    }

    private fun buildEpub(
        manifest: Map<String, String>,
        spine: List<String>,
        chapters: Map<String, String>
    ): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            fun put(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put(
                "META-INF/container.xml",
                "<?xml version=\"1.0\"?>" +
                    "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">" +
                    "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" " +
                    "media-type=\"application/oebps-package+xml\"/></rootfiles></container>"
            )
            val manifestXml = manifest.entries.joinToString("") { (id, href) ->
                "<item id=\"$id\" href=\"$href\" media-type=\"application/xhtml+xml\"/>"
            }
            val spineXml = spine.joinToString("") { "<itemref idref=\"$it\"/>" }
            put(
                "OEBPS/content.opf",
                "<?xml version=\"1.0\"?>" +
                    "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">" +
                    "<manifest>$manifestXml</manifest><spine>$spineXml</spine></package>"
            )
            chapters.forEach { (name, content) -> put(name, content) }
        }
        return output.toByteArray()
    }

    private fun epubSnippetToText(src: String, maxchars: Int = 1000): String {
        val epub = buildEpub(
            manifest = mapOf("ch1" to "text/ch1.xhtml"),
            spine = listOf("ch1"),
            chapters = mapOf(
                "OEBPS/text/ch1.xhtml" to """
                    <html><body>
                    $src</body></html>
                """.trimIndent()
            )
        )
        val text = EpubRichFormat.source { ByteArrayInputStream(epub) }.readPart(0, maxchars)!!.text
	return text
    }
}
