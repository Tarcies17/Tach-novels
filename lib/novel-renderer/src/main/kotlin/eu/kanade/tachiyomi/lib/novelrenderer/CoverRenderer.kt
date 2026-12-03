package eu.kanade.tachiyomi.lib.novelrenderer

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Generates sleek minimalist light-novel book covers (600x860 PNG) for sources
 * that don't provide cover artwork (such as Syosetu / 小説家になろう).
 */
object CoverRenderer {

    private data class CoverPalette(
        val topRgb: Int,
        val bottomRgb: Int,
        val accentRgb: Int,
        val textRgb: Int,
        val subRgb: Int,
    )

    private val PALETTES = listOf(
        CoverPalette(0x1E293B, 0x0F172A, 0x38BDF8, 0xF8FAFC, 0x94A3B8), // Deep Slate Sky
        CoverPalette(0x312E81, 0x1E1B4B, 0xA78BFA, 0xF5F3FF, 0xC4B5FD), // Indigo Twilight
        CoverPalette(0x134E4A, 0x042F2E, 0x2DD4BF, 0xF0FDFA, 0x99F6E4), // Emerald Teal
        CoverPalette(0x7C2D12, 0x431407, 0xFB923C, 0xFFF7ED, 0xFDBA74), // Warm Terracotta
        CoverPalette(0x4C1D95, 0x2E1065, 0xF472B6, 0xFAF5FF, 0xE9D5FF), // Royal Violet
        CoverPalette(0x1E3A5F, 0x0B192C, 0x60A5FA, 0xEFF6FF, 0xBFDBFE), // Midnight Navy
        CoverPalette(0x3F3F46, 0x18181B, 0xFACC15, 0xFAFAFA, 0xA1A1AA), // Charcoal Gold
        CoverPalette(0x881337, 0x4C0519, 0xFDA4AF, 0xFFF1F2, 0xFECDD3), // Crimson Rose
    )

    fun renderCover(
        title: String,
        author: String,
        badge: String,
        font: TrueTypeFont?,
    ): ByteArray {
        val w = 600
        val h = 860
        val rgb = ByteArray(w * h * 3)
        val palette = PALETTES[abs(title.hashCode()) % PALETTES.size]

        // 1. Vertical gradient background + subtle left book spine highlight
        val r0 = (palette.topRgb shr 16) and 0xFF
        val g0 = (palette.topRgb shr 8) and 0xFF
        val b0 = palette.topRgb and 0xFF
        val r1 = (palette.bottomRgb shr 16) and 0xFF
        val g1 = (palette.bottomRgb shr 8) and 0xFF
        val b1 = palette.bottomRgb and 0xFF

        for (y in 0 until h) {
            val t = y.toFloat() / (h - 1).toFloat()
            val br = (r0 + (r1 - r0) * t).toInt()
            val bg = (g0 + (g1 - g0) * t).toInt()
            val bb = (b0 + (b1 - b0) * t).toInt()
            val rowOff = y * w * 3
            for (x in 0 until w) {
                val spineShade = when {
                    x < 22 -> -18
                    x in 22..25 -> 16
                    x in 26..30 -> -10
                    else -> 0
                }
                val o = rowOff + x * 3
                rgb[o] = (br + spineShade).coerceIn(0, 255).toByte()
                rgb[o + 1] = (bg + spineShade).coerceIn(0, 255).toByte()
                rgb[o + 2] = (bb + spineShade).coerceIn(0, 255).toByte()
            }
        }

        // 2. Decorative frame and top accent bar
        fillRectRgb(rgb, w, h, 56, 62, w - 104, 6, palette.accentRgb)
        strokeRectRgb(rgb, w, h, 56, 62, w - 104, h - 124, palette.accentRgb, 0.25f)

        // 3. Top badge (e.g., 小説家になろう / Genre)
        if (badge.isNotBlank()) {
            drawRgbText(rgb, w, h, badge.take(20), 76f, 128, 24, palette.accentRgb, font)
        }

        // 4. Wrapped book title (up to 6 lines, auto-sized)
        val titleSize = when {
            title.length <= 16 -> 44
            title.length <= 32 -> 38
            else -> 32
        }
        val titleLines = TextPaginator.wrapText(title.trim(), (w - 152).toFloat(), titleSize.toFloat(), font).take(7)
        val lineH = (titleSize * 1.45f).toInt()
        var curY = 230
        for (line in titleLines) {
            drawRgbText(rgb, w, h, line, 76f, curY, titleSize, palette.textRgb, font)
            drawRgbText(rgb, w, h, line, 77f, curY, titleSize, palette.textRgb, font, alphaScale = 0.55f)
            curY += lineH
        }

        // 5. Divider + author at bottom
        fillRectRgb(rgb, w, h, 76, h - 168, 96, 4, palette.accentRgb)
        if (author.isNotBlank()) {
            val authorLines = TextPaginator.wrapText(author.trim(), (w - 152).toFloat(), 26f, font).take(2)
            var ay = h - 124
            for (al in authorLines) {
                drawRgbText(rgb, w, h, al, 76f, ay, 26, palette.subRgb, font)
                ay += 36
            }
        }

        return PngEncoder.encodeRgbPng(w, h, rgb)
    }

    private fun drawRgbText(
        rgb: ByteArray,
        w: Int,
        h: Int,
        text: String,
        startX: Float,
        baselineY: Int,
        fontSize: Int,
        colorRgb: Int,
        font: TrueTypeFont?,
        alphaScale: Float = 1f,
    ) {
        if (font == null) return
        val cr = (colorRgb shr 16) and 0xFF
        val cg = (colorRgb shr 8) and 0xFF
        val cb = colorRgb and 0xFF
        var penX = startX
        var idx = 0
        while (idx < text.length) {
            val cp = text.codePointAt(idx)
            idx += Character.charCount(cp)
            val glyph = font.rasterize(cp, fontSize)
            val dstX = penX.roundToInt() + glyph.offsetX
            val dstY = baselineY + glyph.offsetY
            val y0 = max(0, -dstY)
            val y1 = min(glyph.height, h - dstY)
            val x0 = max(0, -dstX)
            val x1 = min(glyph.width, w - dstX)
            for (gy in y0 until y1) {
                val srcRow = gy * glyph.width
                val dstRow = (dstY + gy) * w
                for (gx in x0 until x1) {
                    val rawA = glyph.alpha[srcRow + gx].toInt() and 0xFF
                    if (rawA == 0) continue
                    val a = (rawA * alphaScale) / 255f
                    val invA = 1f - a
                    val o = (dstRow + dstX + gx) * 3
                    rgb[o] = ((rgb[o].toInt() and 0xFF) * invA + cr * a).toInt().coerceIn(0, 255).toByte()
                    rgb[o + 1] = ((rgb[o + 1].toInt() and 0xFF) * invA + cg * a).toInt().coerceIn(0, 255).toByte()
                    rgb[o + 2] = ((rgb[o + 2].toInt() and 0xFF) * invA + cb * a).toInt().coerceIn(0, 255).toByte()
                }
            }
            penX += glyph.advancePx
        }
    }

    private fun fillRectRgb(rgb: ByteArray, w: Int, h: Int, x: Int, y: Int, rw: Int, rh: Int, colorRgb: Int) {
        val cr = ((colorRgb shr 16) and 0xFF).toByte()
        val cg = ((colorRgb shr 8) and 0xFF).toByte()
        val cb = (colorRgb and 0xFF).toByte()
        for (py in max(0, y) until min(h, y + rh)) {
            val row = py * w
            for (px in max(0, x) until min(w, x + rw)) {
                val o = (row + px) * 3
                rgb[o] = cr
                rgb[o + 1] = cg
                rgb[o + 2] = cb
            }
        }
    }

    private fun strokeRectRgb(
        rgb: ByteArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
        rw: Int,
        rh: Int,
        colorRgb: Int,
        alpha: Float,
    ) {
        val cr = (colorRgb shr 16) and 0xFF
        val cg = (colorRgb shr 8) and 0xFF
        val cb = colorRgb and 0xFF
        val invA = 1f - alpha
        fun blend(px: Int, py: Int) {
            if (px !in 0 until w || py !in 0 until h) return
            val o = (py * w + px) * 3
            rgb[o] = ((rgb[o].toInt() and 0xFF) * invA + cr * alpha).toInt().toByte()
            rgb[o + 1] = ((rgb[o + 1].toInt() and 0xFF) * invA + cg * alpha).toInt().toByte()
            rgb[o + 2] = ((rgb[o + 2].toInt() and 0xFF) * invA + cb * alpha).toInt().toByte()
        }
        for (px in x until x + rw) {
            blend(px, y)
            blend(px, y + rh - 1)
        }
        for (py in y until y + rh) {
            blend(x, py)
            blend(x + rw - 1, py)
        }
    }
}
