package eu.kanade.tachiyomi.lib.novelrenderer

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders a [TextPaginator.NovelPageItem.TextPage] into a crisp, anti-aliased 8-bit indexed PNG.
 * Uses 100% pure Kotlin software compositing over [TrueTypeFont] + [PngEncoder].
 */
object NovelPageRenderer {

    // Palette ranges matching PngEncoder.buildThemePalette:
    //   0..223  : bg -> text (224 levels)
    //   224..247: bg -> muted (24 levels)
    //   248..255: bg -> accent (8 levels)
    private const val TEXT_MAX_LEVEL = 223
    private const val MUTED_BASE = 224
    private const val MUTED_MAX_LEVEL = 23
    private const val ACCENT_BASE = 248
    private const val ACCENT_SOLID = 255

    fun renderPage(
        page: TextPaginator.NovelPageItem.TextPage,
        font: TrueTypeFont?,
        config: RenderConfig,
    ): ByteArray {
        val w = config.pageWidth
        val h = config.pageHeight
        val pixels = ByteArray(w * h) // initialized to 0 (theme.bgRgb)
        val palette = PngEncoder.buildThemePalette(config.theme)

        val headerFontSize = (config.fontSize * 0.56f).toInt().coerceIn(20, 32)

        // 1. Header (chapter title + thin separator line)
        if (config.showHeaderFooter) {
            val headerBaseline = (config.paddingTop * 0.54f).toInt()
            val headerTitle = ellipsize(page.chapterTitle, (config.contentWidth - 20).toFloat(), headerFontSize.toFloat(), font)
            drawTextMuted(
                pixels = pixels,
                pageW = w,
                pageH = h,
                text = headerTitle,
                startX = config.paddingHorizontal.toFloat(),
                baselineY = headerBaseline,
                fontSize = headerFontSize,
                font = font,
            )
            val dividerY = (config.paddingTop * 0.72f).toInt()
            drawHorizontalLine(pixels, w, h, config.paddingHorizontal, w - config.paddingHorizontal, dividerY, (MUTED_BASE + 6).toByte())
        }

        // 2. Body lines & Headings
        val contentTop = config.paddingTop
        for (line in page.lines) {
            val ascent = font?.getAscentPx(line.fontSize.toFloat()) ?: (line.fontSize * 0.82f)
            val baselineY = contentTop + line.yOffset + ascent.roundToInt()
            val startX = if (line.centered) {
                val lineW = TextPaginator.measureTextWidth(line.text, line.fontSize.toFloat(), font)
                ((w - lineW) * 0.5f).coerceAtLeast(config.paddingHorizontal.toFloat())
            } else {
                config.paddingHorizontal.toFloat()
            }

            when (line.kind) {
                TextPaginator.LineKind.HEADING -> {
                    // Faux-bold by subtle +1px horizontal pass for crisp chapter titles
                    drawTextPrimary(pixels, w, h, line.text, startX, baselineY, line.fontSize, font)
                    drawTextPrimary(pixels, w, h, line.text, startX + 1.1f, baselineY, line.fontSize, font, weightScale = 0.65f)
                }
                TextPaginator.LineKind.SEPARATOR -> {
                    drawTextMuted(pixels, w, h, line.text, startX, baselineY, line.fontSize, font)
                }
                TextPaginator.LineKind.BODY -> {
                    drawTextPrimary(pixels, w, h, line.text, startX, baselineY, line.fontSize, font)
                }
            }
        }

        // 3. Footer (reading progress bar + page counter)
        if (config.showHeaderFooter) {
            val footerTop = h - config.paddingBottom
            val barY = footerTop + (config.paddingBottom * 0.24f).toInt()
            val barX0 = config.paddingHorizontal
            val barX1 = w - config.paddingHorizontal
            val barW = barX1 - barX0
            drawRect(pixels, w, h, barX0, barY, barW, 3, (MUTED_BASE + 5).toByte())

            val progress = if (page.totalTextPages > 0) {
                (page.pageNumber.toFloat() / page.totalTextPages.toFloat()).coerceIn(0f, 1f)
            } else 1f
            val fillW = (barW * progress).roundToInt().coerceAtLeast(4)
            drawRect(pixels, w, h, barX0, barY, fillW, 3, ACCENT_SOLID.toByte())

            val pageLabel = "${page.pageNumber} / ${page.totalTextPages}"
            val labelW = TextPaginator.measureTextWidth(pageLabel, headerFontSize.toFloat(), font)
            val footerBaseline = footerTop + (config.paddingBottom * 0.68f).toInt()
            drawTextMuted(
                pixels = pixels,
                pageW = w,
                pageH = h,
                text = pageLabel,
                startX = (w - config.paddingHorizontal - labelW).coerceAtLeast(config.paddingHorizontal.toFloat()),
                baselineY = footerBaseline,
                fontSize = headerFontSize,
                font = font,
            )

            val percentLabel = "${(progress * 100).roundToInt()}%"
            drawTextMuted(
                pixels = pixels,
                pageW = w,
                pageH = h,
                text = percentLabel,
                startX = config.paddingHorizontal.toFloat(),
                baselineY = footerBaseline,
                fontSize = headerFontSize,
                font = font,
            )
        }

        return PngEncoder.encodePalettePng(w, h, pixels, palette)
    }

    /**
     * Renders an instructional / error message page (e.g., when login via WebView is needed).
     */
    fun renderNoticePage(
        title: String,
        messages: List<String>,
        font: TrueTypeFont?,
        config: RenderConfig,
    ): ByteArray {
        val blocks = ArrayList<NovelBlock>()
        blocks.add(NovelBlock.Heading(title, level = 1))
        for (m in messages) {
            blocks.add(NovelBlock.Paragraph(m, indent = false))
        }
        val pages = TextPaginator.paginate(NovelChapter(title, blocks), font, config)
        val first = pages.firstOrNull() as? TextPaginator.NovelPageItem.TextPage
            ?: TextPaginator.NovelPageItem.TextPage(title, 1, 1, emptyList())
        return renderPage(first, font, config)
    }

    private fun drawTextPrimary(
        pixels: ByteArray,
        pageW: Int,
        pageH: Int,
        text: String,
        startX: Float,
        baselineY: Int,
        fontSize: Int,
        font: TrueTypeFont?,
        weightScale: Float = 1f,
    ) {
        var penX = startX
        var idx = 0
        while (idx < text.length) {
            val cp = text.codePointAt(idx)
            idx += Character.charCount(cp)
            if (cp == '\n'.code || cp == '\r'.code) continue
            if (font != null) {
                val glyph = font.rasterize(cp, fontSize)
                blitGlyphPrimary(pixels, pageW, pageH, glyph, penX.roundToInt() + glyph.offsetX, baselineY + glyph.offsetY, weightScale)
                penX += glyph.advancePx
            } else {
                penX += drawAsciiFallback(pixels, pageW, pageH, cp, penX.roundToInt(), baselineY, fontSize, TEXT_MAX_LEVEL)
            }
        }
    }

    private fun drawTextMuted(
        pixels: ByteArray,
        pageW: Int,
        pageH: Int,
        text: String,
        startX: Float,
        baselineY: Int,
        fontSize: Int,
        font: TrueTypeFont?,
    ) {
        var penX = startX
        var idx = 0
        while (idx < text.length) {
            val cp = text.codePointAt(idx)
            idx += Character.charCount(cp)
            if (cp == '\n'.code || cp == '\r'.code) continue
            if (font != null) {
                val glyph = font.rasterize(cp, fontSize)
                blitGlyphMuted(pixels, pageW, pageH, glyph, penX.roundToInt() + glyph.offsetX, baselineY + glyph.offsetY)
                penX += glyph.advancePx
            } else {
                penX += drawAsciiFallback(pixels, pageW, pageH, cp, penX.roundToInt(), baselineY, fontSize, MUTED_BASE + MUTED_MAX_LEVEL)
            }
        }
    }

    private fun blitGlyphPrimary(
        pixels: ByteArray,
        pageW: Int,
        pageH: Int,
        glyph: TrueTypeFont.RasterizedGlyph,
        dstX: Int,
        dstY: Int,
        weightScale: Float,
    ) {
        if (glyph.width == 0 || glyph.height == 0) return
        val y0 = max(0, -dstY)
        val y1 = min(glyph.height, pageH - dstY)
        val x0 = max(0, -dstX)
        val x1 = min(glyph.width, pageW - dstX)
        if (y0 >= y1 || x0 >= x1) return

        val src = glyph.alpha
        for (gy in y0 until y1) {
            val srcRow = gy * glyph.width
            val dstRow = (dstY + gy) * pageW + dstX
            for (gx in x0 until x1) {
                val a = src[srcRow + gx].toInt() and 0xFF
                if (a == 0) continue
                val scaled = if (weightScale == 1f) {
                    (a * TEXT_MAX_LEVEL + 127) / 255
                } else {
                    ((a * weightScale * TEXT_MAX_LEVEL) / 255f + 0.5f).toInt()
                }.coerceIn(0, TEXT_MAX_LEVEL)
                val dstIdx = dstRow + gx
                val cur = pixels[dstIdx].toInt() and 0xFF
                if (cur <= TEXT_MAX_LEVEL) {
                    // Smooth additive saturation for overlapping faux-bold passes
                    val merged = min(TEXT_MAX_LEVEL, max(cur, scaled) + min(cur, scaled) / 3)
                    pixels[dstIdx] = merged.toByte()
                } else {
                    pixels[dstIdx] = scaled.toByte()
                }
            }
        }
    }

    private fun blitGlyphMuted(
        pixels: ByteArray,
        pageW: Int,
        pageH: Int,
        glyph: TrueTypeFont.RasterizedGlyph,
        dstX: Int,
        dstY: Int,
    ) {
        if (glyph.width == 0 || glyph.height == 0) return
        val y0 = max(0, -dstY)
        val y1 = min(glyph.height, pageH - dstY)
        val x0 = max(0, -dstX)
        val x1 = min(glyph.width, pageW - dstX)
        if (y0 >= y1 || x0 >= x1) return

        val src = glyph.alpha
        for (gy in y0 until y1) {
            val srcRow = gy * glyph.width
            val dstRow = (dstY + gy) * pageW + dstX
            for (gx in x0 until x1) {
                val a = src[srcRow + gx].toInt() and 0xFF
                if (a == 0) continue
                val level = (a * MUTED_MAX_LEVEL + 127) / 255
                if (level > 0) {
                    pixels[dstRow + gx] = (MUTED_BASE + level).toByte()
                }
            }
        }
    }

    private fun drawHorizontalLine(
        pixels: ByteArray,
        pageW: Int,
        pageH: Int,
        x0: Int,
        x1: Int,
        y: Int,
        colorIdx: Byte,
    ) {
        if (y !in 0 until pageH) return
        val sx = x0.coerceIn(0, pageW)
        val ex = x1.coerceIn(0, pageW)
        val row = y * pageW
        for (x in sx until ex) {
            pixels[row + x] = colorIdx
        }
    }

    private fun drawRect(
        pixels: ByteArray,
        pageW: Int,
        pageH: Int,
        x: Int,
        y: Int,
        rectW: Int,
        rectH: Int,
        colorIdx: Byte,
    ) {
        val sx = x.coerceIn(0, pageW)
        val ex = (x + rectW).coerceIn(0, pageW)
        val sy = y.coerceIn(0, pageH)
        val ey = (y + rectH).coerceIn(0, pageH)
        for (py in sy until ey) {
            val row = py * pageW
            for (px in sx until ex) {
                pixels[row + px] = colorIdx
            }
        }
    }

    private fun ellipsize(text: String, maxWidth: Float, fontSize: Float, font: TrueTypeFont?): String {
        if (text.isEmpty()) return ""
        if (TextPaginator.measureTextWidth(text, fontSize, font) <= maxWidth) return text
        val ellipsis = "…"
        val ellW = TextPaginator.measureTextWidth(ellipsis, fontSize, font)
        var acc = 0f
        val sb = StringBuilder()
        var idx = 0
        while (idx < text.length) {
            val cp = text.codePointAt(idx)
            val cw = TextPaginator.measureChar(cp, fontSize, font)
            if (acc + cw + ellW > maxWidth) break
            sb.appendCodePoint(cp)
            acc += cw
            idx += Character.charCount(cp)
        }
        return sb.append(ellipsis).toString()
    }

    // Minimalist geometric fallback only used if NO TTF could be loaded at all (offline + no system TTF)
    private fun drawAsciiFallback(
        pixels: ByteArray,
        pageW: Int,
        pageH: Int,
        cp: Int,
        x: Int,
        baselineY: Int,
        fontSize: Int,
        colorIdx: Int,
    ): Float {
        if (cp <= 0x20 || cp == 0x3000) return if (cp == 0x3000) fontSize.toFloat() else fontSize * 0.5f
        val w = (fontSize * 0.65f).toInt().coerceAtLeast(6)
        val h = (fontSize * 0.72f).toInt().coerceAtLeast(8)
        val top = baselineY - h
        val c = colorIdx.toByte()
        for (py in top until baselineY) {
            if (py !in 0 until pageH) continue
            for (px in x until x + w) {
                if (px !in 0 until pageW) continue
                if (py == top || py == baselineY - 1 || px == x || px == x + w - 1) {
                    pixels[py * pageW + px] = c
                }
            }
        }
        return (w + fontSize * 0.15f)
    }
}
