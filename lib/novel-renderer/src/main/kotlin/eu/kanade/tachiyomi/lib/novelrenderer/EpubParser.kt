package eu.kanade.tachiyomi.lib.novelrenderer

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * Pure-Kotlin EPUB (ZIP + OPF + XHTML) parser.
 * Extracts text headings, paragraphs, and embedded illustrations in exact spine reading order.
 */
object EpubParser {

    fun parse(epubBytes: ByteArray, fallbackTitle: String): NovelChapter {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(epubBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    entries[normalizeZipPath(entry.name)] = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val opfPath = findOpfPath(entries)
            ?: entries.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
        val opfDir = opfPath?.substringBeforeLast('/', "") ?: ""

        val spinePaths = if (opfPath != null && entries.containsKey(opfPath)) {
            parseOpfSpine(entries[opfPath]!!, opfDir)
        } else {
            entries.keys
                .filter { it.endsWith(".xhtml", true) || it.endsWith(".html", true) || it.endsWith(".htm", true) }
                .sorted()
        }

        val blocks = ArrayList<NovelBlock>()
        for (docPath in spinePaths) {
            val bytes = entries[docPath] ?: continue
            val docDir = docPath.substringBeforeLast('/', "")
            val html = bytes.toString(Charsets.UTF_8)
            val doc = Jsoup.parse(html)
            doc.select("rt, rp, script, style").remove()
            val body = doc.body() ?: continue
            extractElements(body, docDir, entries, blocks)
        }

        return NovelChapter(title = fallbackTitle, blocks = blocks)
    }

    private fun extractElements(
        root: Element,
        docDir: String,
        entries: Map<String, ByteArray>,
        out: MutableList<NovelBlock>,
    ) {
        for (child in root.children()) {
            val tag = child.tagName().lowercase()
            when (tag) {
                "h1", "h2", "h3", "h4" -> {
                    val t = child.text().trim()
                    if (t.isNotEmpty()) {
                        out.add(NovelBlock.Heading(t, level = if (tag == "h1" || tag == "h2") 1 else 2))
                    }
                }
                "hr" -> out.add(NovelBlock.Separator)
                "img" -> emitImage(child.attr("src"), docDir, entries, out)
                "image" -> {
                    val href = child.attr("xlink:href").ifBlank { child.attr("href") }
                    emitImage(href, docDir, entries, out)
                }
                "p" -> {
                    val imgs = child.select("img, image")
                    for (img in imgs) {
                        val src = img.attr("src").ifBlank { img.attr("xlink:href").ifBlank { img.attr("href") } }
                        emitImage(src, docDir, entries, out)
                    }
                    val t = child.text().trim()
                    if (t.isNotEmpty()) {
                        out.add(NovelBlock.Paragraph(t))
                    }
                }
                "svg" -> {
                    for (img in child.select("image")) {
                        val href = img.attr("xlink:href").ifBlank { img.attr("href") }
                        emitImage(href, docDir, entries, out)
                    }
                }
                "div", "section", "article", "main", "blockquote", "figure" -> {
                    if (child.children().isEmpty()) {
                        val t = child.text().trim()
                        if (t.isNotEmpty()) out.add(NovelBlock.Paragraph(t))
                    } else {
                        extractElements(child, docDir, entries, out)
                    }
                }
                else -> {
                    if (child.children().isNotEmpty()) {
                        extractElements(child, docDir, entries, out)
                    } else {
                        val t = child.text().trim()
                        if (t.isNotEmpty()) out.add(NovelBlock.Paragraph(t))
                    }
                }
            }
        }
    }

    private fun emitImage(
        rawHref: String,
        docDir: String,
        entries: Map<String, ByteArray>,
        out: MutableList<NovelBlock>,
    ) {
        if (rawHref.isBlank()) return
        val resolved = resolveRelativePath(docDir, rawHref.substringBefore('#').substringBefore('?'))
        val bytes = entries[resolved] ?: return
        val lower = resolved.lowercase()
        val mime = when {
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".gif") -> "image/gif"
            else -> "image/jpeg"
        }
        out.add(NovelBlock.InlineImage(bytes, mime))
    }

    private fun findOpfPath(entries: Map<String, ByteArray>): String? {
        val containerBytes = entries["META-INF/container.xml"] ?: return null
        val doc = Jsoup.parse(containerBytes.toString(Charsets.UTF_8), "", Parser.xmlParser())
        val fullPath = doc.selectFirst("rootfile")?.attr("full-path") ?: return null
        return normalizeZipPath(fullPath)
    }

    private fun parseOpfSpine(opfBytes: ByteArray, opfDir: String): List<String> {
        val doc = Jsoup.parse(opfBytes.toString(Charsets.UTF_8), "", Parser.xmlParser())
        val manifest = HashMap<String, String>()
        for (item in doc.select("manifest > item")) {
            val id = item.attr("id")
            val href = item.attr("href")
            if (id.isNotBlank() && href.isNotBlank()) {
                manifest[id] = resolveRelativePath(opfDir, href)
            }
        }
        val spine = ArrayList<String>()
        for (ref in doc.select("spine > itemref")) {
            val idref = ref.attr("idref")
            val path = manifest[idref] ?: continue
            spine.add(path)
        }
        return spine
    }

    private fun resolveRelativePath(baseDir: String, relative: String): String {
        val combined = if (baseDir.isEmpty() || relative.startsWith("/")) {
            relative.trimStart('/')
        } else {
            "$baseDir/$relative"
        }
        val parts = ArrayList<String>()
        for (seg in combined.replace('\\', '/').split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(seg)
            }
        }
        return parts.joinToString("/")
    }

    private fun normalizeZipPath(path: String): String =
        path.replace('\\', '/').trimStart('/')
}
