package eu.kanade.tachiyomi.lib.novelrenderer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RendererTest {

    @Test
    fun testRenderChineseAndJapanesePagesAndCover() {
        val outDir = File("build/test-pngs").apply { mkdirs() }
        val config = RenderConfig(
            pageWidth = 1080,
            pageHeight = 1920,
            fontSize = 44,
            theme = RenderTheme.SEPIA,
            fontChoice = "system",
        )
        val font = FontManager.getFont(config, null, null)
        assertNotNull("Expected a valid CJK TrueType font (system or downloaded)", font)

        val chapter = NovelChapter(
            title = "第一卷 第1话 与天使相遇",
            blocks = listOf(
                NovelBlock.Heading("第一卷 第1话 与天使相遇", level = 1),
                NovelBlock.Paragraph("「你在干嘛？」"),
                NovelBlock.Paragraph("藤宫周和她──椎名真昼第一次说话，是在连绵细雨中看到她坐在公园秋千上的时候。周今年升上高一后，便展开独居生活，而在他住的公寓房间右邻，住着一位天使。"),
                NovelBlock.Paragraph("所谓的天使当然只是一种比喻，但椎名真昼这名少女就是如此美丽可爱，使得这个比喻就像真的一样。她那保养得宜的亚麻色长直发总是柔顺有光泽，透亮的乳白色肌肤保持着没有一丝粗糙的光滑感。"),
                NovelBlock.Separator,
                NovelBlock.Heading("日本語テスト（小説家になろう）", level = 2),
                NovelBlock.Paragraph("――これは本気でヤバい。固い地べたの感触を顔面に味わい、彼は自分がうつ伏せに倒れたのだと気付いた。English words like Tachimanga v1.4.1 should wrap cleanly without splitting mid-word!"),
                NovelBlock.Image("https://example.com/illustration.jpg"),
                NovelBlock.Paragraph("插图之后的段落内容会自动开启新的一页，确保图文阅读顺序与原版轻小说完全一致。"),
            ),
        )

        val items = TextPaginator.paginate(chapter, font, config)
        assertTrue("Should contain text pages and illustration", items.size >= 3)
        assertTrue("Should preserve remote image block", items.any { it is TextPaginator.NovelPageItem.RemoteImage })

        val t0 = System.currentTimeMillis()
        var pageCount = 0
        for (item in items) {
            if (item is TextPaginator.NovelPageItem.TextPage) {
                val png = NovelPageRenderer.renderPage(item, font, config)
                assertTrue("PNG signature invalid", png.size > 1000 && png[0] == 0x89.toByte() && png[1] == 0x50.toByte())
                File(outDir, "page_${item.pageNumber}_sepia.png").writeBytes(png)
                pageCount++
            }
        }
        val elapsed = System.currentTimeMillis() - t0
        println("Rendered $pageCount pages in ${elapsed}ms")
        assertTrue(pageCount >= 2)

        // Also render dark mode sample
        val firstText = items.first { it is TextPaginator.NovelPageItem.TextPage } as TextPaginator.NovelPageItem.TextPage
        val darkPng = NovelPageRenderer.renderPage(firstText, font, config.copy(theme = RenderTheme.DARK))
        File(outDir, "page_1_dark.png").writeBytes(darkPng)

        // Also render Syosetu-style dynamic cover
        val coverPng = CoverRenderer.renderCover(
            title = "とんでもスキルで異世界放浪メシ",
            author = "江口 連",
            badge = "小説家になろう · ハイファンタジー",
            font = font,
        )
        assertTrue("Cover PNG too small", coverPng.size > 5000)
        File(outDir, "cover_syosetu.png").writeBytes(coverPng)
        assertEquals(0x89.toByte(), coverPng[0])
    }

    @Test
    fun testEpubParserExtractsChaptersAndIllustrations() {
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            fun put(name: String, bytes: ByteArray) {
                zos.putNextEntry(java.util.zip.ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
            put(
                "META-INF/container.xml",
                """<?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent().toByteArray(),
            )
            put(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <manifest>
                    <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="img1" href="Images/ill1.png" media-type="image/png"/>
                  </manifest>
                  <spine><itemref idref="ch1"/></spine>
                </package>""".trimIndent().toByteArray(),
            )
            put(
                "OEBPS/Text/ch1.xhtml",
                """<html><body>
                  <h1>第一卷 序章</h1>
                  <p>这是来自 Hikarinagi EPUB 分卷的测试段落。</p>
                  <p><img src="../Images/ill1.png"/></p>
                  <p>插图后的第二段文字。</p>
                </body></html>""".trimIndent().toByteArray(),
            )
            // Tiny valid 2x2 PNG bytes
            val tinyPng = PngEncoder.encodePalettePng(2, 2, ByteArray(4), PngEncoder.buildThemePalette(RenderTheme.SEPIA))
            put("OEBPS/Images/ill1.png", tinyPng)
        }

        val chapter = EpubParser.parse(baos.toByteArray(), "测试卷")
        assertTrue("Expected Heading", chapter.blocks.any { it is NovelBlock.Heading && it.text.contains("序章") })
        assertTrue("Expected Paragraphs", chapter.blocks.count { it is NovelBlock.Paragraph } == 2)
        assertTrue("Expected InlineImage", chapter.blocks.any { it is NovelBlock.InlineImage && it.mimeType == "image/png" })
    }

    @Test
    fun testKinsokuNoLineStartPunctuation() {
        val config = RenderConfig(fontChoice = "system")
        val font = FontManager.getFont(config, null, null)
        val longText = "这是一段用来测试中文标点避头尾排版规则的长段落，包含逗号、句号。还有「引号」以及（括号）！确保每一行开头都不会出现孤立的句号或逗号。"
        val lines = TextPaginator.wrapText(longText, 420f, 44f, font)
        assertTrue(lines.size >= 3)
        val forbiddenStart = "，。、；：！？）」』】"
        for (line in lines) {
            assertTrue("Line should not start with closing punctuation: $line", forbiddenStart.indexOf(line.first()) < 0)
        }
    }
}
