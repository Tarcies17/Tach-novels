package eu.kanade.tachiyomi.lib.novelrenderer

/**
 * Paginates a [NovelChapter] into a sequence of [NovelPageItem]s (rendered text pages
 * interleaved with full-resolution illustration pages).
 *
 * Implements CJK book typography rules:
 *  - Accurate advance width measurement via [TrueTypeFont]
 *  - Kinsoku Shori (避头尾标点禁则): prevents closing punctuation at line start
 *    and opening punctuation dangling at line end
 *  - Clean word wrapping for Latin/numeric tokens
 *  - Optional 2-em CJK paragraph indentation
 */
object TextPaginator {

    enum class LineKind {
        BODY,
        HEADING,
        SEPARATOR,
    }

    data class PositionedLine(
        val text: String,
        val yOffset: Int, // baseline or top offset within content area
        val fontSize: Int,
        val kind: LineKind = LineKind.BODY,
        val centered: Boolean = false,
    )

    sealed class NovelPageItem {
        data class TextPage(
            val chapterTitle: String,
            val pageNumber: Int, // 1-based text page index
            val totalTextPages: Int,
            val lines: List<PositionedLine>,
        ) : NovelPageItem()

        data class RemoteImage(
            val url: String,
            val referer: String? = null,
        ) : NovelPageItem()

        data class EmbeddedImage(
            val bytes: ByteArray,
            val mimeType: String,
        ) : NovelPageItem()
    }

    // Characters that MUST NOT start a line (行首禁则)
    private const val NO_LINE_START =
        "，。、；：！？）》」』】〉》”’…—·～〜.,;:!?)]}％‰℃°々ゝゞヽヾーぁぃぅぇぉっゃゅょァィゥェォッャュョ"

    // Characters that MUST NOT end a line (行尾禁则)
    private const val NO_LINE_END =
        "（《「『【〈《“‘([{￥¥\$"

    fun paginate(
        chapter: NovelChapter,
        font: TrueTypeFont?,
        config: RenderConfig,
    ): List<NovelPageItem> {
        val rawItems = ArrayList<NovelPageItem>()
        val contentWidth = config.contentWidth.toFloat()
        val maxY = config.contentHeight

        val currentLines = ArrayList<PositionedLine>()
        var cursorY = 0

        fun flushPage() {
            if (currentLines.isNotEmpty()) {
                rawItems.add(
                    NovelPageItem.TextPage(
                        chapterTitle = chapter.title,
                        pageNumber = 0,
                        totalTextPages = 0,
                        lines = ArrayList(currentLines),
                    )
                )
                currentLines.clear()
                cursorY = 0
            }
        }

        // Start chapter with a clean chapter heading if the first block isn't already a Heading
        val blocks = ArrayList<NovelBlock>(chapter.blocks.size + 1)
        if (chapter.title.isNotBlank() && chapter.blocks.firstOrNull() !is NovelBlock.Heading) {
            blocks.add(NovelBlock.Heading(chapter.title.trim(), level = 1))
        }
        blocks.addAll(chapter.blocks)

        for (block in blocks) {
            when (block) {
                is NovelBlock.Heading -> {
                    val headingText = cleanText(block.text)
                    if (headingText.isEmpty()) continue
                    val headingSize = if (block.level <= 1) {
                        (config.fontSize * 1.32f).toInt().coerceAtLeast(config.fontSize + 8)
                    } else {
                        (config.fontSize * 1.15f).toInt().coerceAtLeast(config.fontSize + 4)
                    }
                    val headingLineH = (headingSize * 1.45f).toInt()
                    val wrapped = wrapText(headingText, contentWidth, headingSize.toFloat(), font)
                    val needed = wrapped.size * headingLineH + (if (cursorY > 0) config.paragraphGap else 0)
                    if (cursorY > 0 && cursorY + needed > maxY) {
                        flushPage()
                    }
                    if (cursorY > 0) {
                        cursorY += (config.paragraphGap * 1.2f).toInt()
                    } else {
                        cursorY += (config.fontSize * 0.35f).toInt()
                    }
                    for (line in wrapped) {
                        if (cursorY + headingLineH > maxY) {
                            flushPage()
                        }
                        currentLines.add(
                            PositionedLine(
                                text = line,
                                yOffset = cursorY,
                                fontSize = headingSize,
                                kind = LineKind.HEADING,
                                centered = block.level <= 1,
                            )
                        )
                        cursorY += headingLineH
                    }
                    cursorY += (config.paragraphGap * 1.3f).toInt()
                }

                is NovelBlock.Paragraph -> {
                    val cleaned = cleanText(block.text)
                    if (cleaned.isEmpty()) continue
                    val text = if (block.indent && config.indentParagraphs && !startsWithIndent(cleaned)) {
                        "\u3000\u3000$cleaned"
                    } else {
                        cleaned
                    }
                    val wrapped = wrapText(text, contentWidth, config.fontSize.toFloat(), font)
                    for (line in wrapped) {
                        if (cursorY + config.lineHeight > maxY) {
                            flushPage()
                        }
                        currentLines.add(
                            PositionedLine(
                                text = line,
                                yOffset = cursorY,
                                fontSize = config.fontSize,
                                kind = LineKind.BODY,
                            )
                        )
                        cursorY += config.lineHeight
                    }
                    cursorY += config.paragraphGap
                }

                is NovelBlock.Separator -> {
                    val sepH = config.lineHeight
                    if (cursorY + sepH > maxY) {
                        flushPage()
                    }
                    currentLines.add(
                        PositionedLine(
                            text = "*    *    *",
                            yOffset = cursorY + config.paragraphGap / 2,
                            fontSize = config.fontSize,
                            kind = LineKind.SEPARATOR,
                            centered = true,
                        )
                    )
                    cursorY += sepH + config.paragraphGap
                }

                is NovelBlock.Image -> {
                    if (block.url.isNotBlank()) {
                        flushPage()
                        rawItems.add(NovelPageItem.RemoteImage(block.url, block.referer))
                    }
                }

                is NovelBlock.InlineImage -> {
                    if (block.bytes.isNotEmpty()) {
                        flushPage()
                        rawItems.add(NovelPageItem.EmbeddedImage(block.bytes, block.mimeType))
                    }
                }
            }
        }

        flushPage()

        if (rawItems.isEmpty()) {
            rawItems.add(
                NovelPageItem.TextPage(
                    chapterTitle = chapter.title,
                    pageNumber = 1,
                    totalTextPages = 1,
                    lines = listOf(
                        PositionedLine(
                            text = "（本章节暂无文字内容）",
                            yOffset = config.fontSize * 2,
                            fontSize = config.fontSize,
                            kind = LineKind.BODY,
                            centered = true,
                        )
                    ),
                )
            )
        }

        // Assign 1-based text page numbering
        val totalText = rawItems.count { it is NovelPageItem.TextPage }
        var textIdx = 0
        return rawItems.map { item ->
            if (item is NovelPageItem.TextPage) {
                textIdx++
                item.copy(pageNumber = textIdx, totalTextPages = totalText)
            } else {
                item
            }
        }
    }

    fun wrapText(
        text: String,
        maxWidth: Float,
        fontSize: Float,
        font: TrueTypeFont?,
    ): List<String> {
        val result = ArrayList<String>()
        val paragraphs = text.split('\n')
        for (para in paragraphs) {
            if (para.isEmpty()) continue
            wrapSingleParagraph(para, maxWidth, fontSize, font, result)
        }
        return result
    }

    private fun wrapSingleParagraph(
        text: String,
        maxWidth: Float,
        fontSize: Float,
        font: TrueTypeFont?,
        out: MutableList<String>,
    ) {
        val codePoints = text.codePoints().toArray()
        val n = codePoints.size
        if (n == 0) return

        var start = 0
        while (start < n) {
            var width = 0f
            var i = start
            var lastWordBreak = -1

            while (i < n) {
                val cp = codePoints[i]
                val cw = measureChar(cp, fontSize, font)
                if (width + cw > maxWidth && i > start) {
                    break
                }
                width += cw
                if (cp == ' '.code) {
                    lastWordBreak = i + 1
                }
                i++
            }

            if (i < n) {
                // Prevent splitting ASCII words/numbers mid-token if a space is nearby
                if (isLatinWordChar(codePoints[i - 1]) && isLatinWordChar(codePoints[i])) {
                    if (lastWordBreak > start && (i - lastWordBreak) <= 18) {
                        i = lastWordBreak
                    }
                }

                // Kinsoku: avoid starting next line with closing punctuation
                val nextCp = codePoints[i]
                if (isNoLineStart(nextCp)) {
                    val nextW = measureChar(nextCp, fontSize, font)
                    // Prefer hanging single closing punctuation slightly into margin if tiny overflow,
                    // otherwise pull previous character down to next line.
                    if (width + nextW <= maxWidth + fontSize * 0.45f) {
                        i++
                    } else if (i - start > 2 && !isNoLineEnd(codePoints[i - 2])) {
                        i--
                    }
                } else if (i - start > 1 && isNoLineEnd(codePoints[i - 1])) {
                    // Avoid leaving opening quote/bracket alone at end of line
                    i--
                }
            }

            if (i <= start) i = start + 1

            val sb = StringBuilder(i - start)
            for (k in start until i) {
                sb.appendCodePoint(codePoints[k])
            }
            val lineStr = sb.toString().trimEnd(' ')
            if (lineStr.isNotEmpty()) {
                out.add(lineStr)
            }
            start = i
            // Trim leading ASCII spaces on wrapped continuation lines (preserve fullwidth \u3000)
            while (start < n && codePoints[start] == ' '.code) {
                start++
            }
        }
    }

    fun measureTextWidth(text: String, fontSize: Float, font: TrueTypeFont?): Float {
        var total = 0f
        var idx = 0
        while (idx < text.length) {
            val cp = text.codePointAt(idx)
            total += measureChar(cp, fontSize, font)
            idx += Character.charCount(cp)
        }
        return total
    }

    fun measureChar(codePoint: Int, fontSize: Float, font: TrueTypeFont?): Float {
        if (font != null) {
            return font.getAdvanceWidth(codePoint, fontSize)
        }
        return if (codePoint in 0x20..0x7E) fontSize * 0.56f else fontSize
    }

    private fun isNoLineStart(cp: Int): Boolean =
        cp <= 0xFFFF && NO_LINE_START.indexOf(cp.toChar()) >= 0

    private fun isNoLineEnd(cp: Int): Boolean =
        cp <= 0xFFFF && NO_LINE_END.indexOf(cp.toChar()) >= 0

    private fun isLatinWordChar(cp: Int): Boolean =
        (cp in 'a'.code..'z'.code) ||
            (cp in 'A'.code..'Z'.code) ||
            (cp in '0'.code..'9'.code) ||
            cp == '\''.code ||
            cp == '-'.code

    private fun startsWithIndent(text: String): Boolean =
        text.startsWith('\u3000') || text.startsWith("  ")

    private fun cleanText(raw: String): String {
        return raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('\u00A0', ' ')
            .trim()
    }
}
