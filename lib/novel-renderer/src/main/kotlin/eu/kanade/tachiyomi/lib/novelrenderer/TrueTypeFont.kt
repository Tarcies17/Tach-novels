package eu.kanade.tachiyomi.lib.novelrenderer

import java.util.Collections
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 100% pure-Kotlin TrueType (.ttf / .ttc) font parser and anti-aliased scanline rasterizer.
 * Zero dependency on android.graphics or java.awt — runs identically on Tachimanga (iOS),
 * Suwayomi (JVM), and Mihon/Tachiyomi (Android) without ever triggering "Stub!" exceptions.
 *
 * Supports:
 *  - Single TTF and TrueType Collection (.ttc) containers
 *  - cmap format 12 (full Unicode / CJK Extension B) and format 4 (BMP: CJK, Kana, Latin, Punctuation)
 *  - glyf simple glyphs (quadratic Bezier curves) and nested compound glyphs (with affine transforms)
 *  - hmtx horizontal advance widths and left-side bearings
 *  - 4x vertical supersampled + exact analytical horizontal scanline coverage rasterization
 *  - Thread-safe LRU glyph bitmap cache
 */
class TrueTypeFont private constructor(
    private val data: ByteArray,
    val unitsPerEm: Int,
    val ascent: Int,
    val descent: Int,
    val lineGap: Int,
    private val numGlyphs: Int,
    private val indexToLocFormat: Int,
    private val numberOfHMetrics: Int,
    private val locaOffset: Int,
    private val glyfOffset: Int,
    private val hmtxOffset: Int,
    private val cmapSubtable: CmapTable,
) {
    data class RasterizedGlyph(
        val width: Int,
        val height: Int,
        val offsetX: Int,
        val offsetY: Int,
        val advancePx: Float,
        val alpha: ByteArray, // 0..255 coverage per pixel
    )

    private sealed class CmapTable {
        abstract fun getGlyphId(codePoint: Int): Int

        class Format4(
            private val data: ByteArray,
            private val segCount: Int,
            private val endCountOff: Int,
            private val startCountOff: Int,
            private val idDeltaOff: Int,
            private val idRangeOffsetOff: Int,
        ) : CmapTable() {
            override fun getGlyphId(codePoint: Int): Int {
                if (codePoint < 0 || codePoint > 0xFFFF) return 0
                var lo = 0
                var hi = segCount - 1
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    val endCode = u16(data, endCountOff + mid * 2)
                    if (codePoint > endCode) {
                        lo = mid + 1
                    } else {
                        val startCode = u16(data, startCountOff + mid * 2)
                        if (codePoint < startCode) {
                            hi = mid - 1
                        } else {
                            val idRangeOffset = u16(data, idRangeOffsetOff + mid * 2)
                            if (idRangeOffset == 0) {
                                val idDelta = s16(data, idDeltaOff + mid * 2)
                                return (codePoint + idDelta) and 0xFFFF
                            } else {
                                val glyphAddr = idRangeOffsetOff + mid * 2 + idRangeOffset + (codePoint - startCode) * 2
                                if (glyphAddr < 0 || glyphAddr + 1 >= data.size) return 0
                                val raw = u16(data, glyphAddr)
                                if (raw == 0) return 0
                                val idDelta = s16(data, idDeltaOff + mid * 2)
                                return (raw + idDelta) and 0xFFFF
                            }
                        }
                    }
                }
                return 0
            }
        }

        class Format12(
            private val data: ByteArray,
            private val nGroups: Int,
            private val groupsOff: Int,
        ) : CmapTable() {
            override fun getGlyphId(codePoint: Int): Int {
                if (codePoint < 0) return 0
                var lo = 0
                var hi = nGroups - 1
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    val off = groupsOff + mid * 12
                    val startChar = u32Long(data, off)
                    val endChar = u32Long(data, off + 4)
                    val cp = codePoint.toLong()
                    if (cp < startChar) {
                        hi = mid - 1
                    } else if (cp > endChar) {
                        lo = mid + 1
                    } else {
                        val startGlyph = u32Long(data, off + 8)
                        return (startGlyph + (cp - startChar)).toInt()
                    }
                }
                return 0
            }
        }
    }

    private val glyphCache = Collections.synchronizedMap(
        object : LinkedHashMap<Long, RasterizedGlyph>(512, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, RasterizedGlyph>?): Boolean {
                return size > MAX_CACHED_GLYPHS
            }
        }
    )

    fun scaleForPixelHeight(pixelHeight: Float): Float = pixelHeight / unitsPerEm.toFloat()

    fun getGlyphId(codePoint: Int): Int {
        val gid = cmapSubtable.getGlyphId(codePoint)
        return if (gid in 0 until numGlyphs) gid else 0
    }

    fun hasGlyph(codePoint: Int): Boolean = getGlyphId(codePoint) != 0

    fun getAdvanceWidth(codePoint: Int, pixelSize: Float): Float {
        if (codePoint == '\t'.code) return pixelSize * 2f
        if (codePoint == '\u3000'.code) return pixelSize
        val gid = getGlyphId(codePoint)
        if (gid == 0 && codePoint != 0) {
            // Fallback advance width if glyph is missing
            return if (codePoint in 0x20..0x7E) pixelSize * 0.55f else pixelSize
        }
        return getGlyphAdvanceUnits(gid) * scaleForPixelHeight(pixelSize)
    }

    private fun getGlyphAdvanceUnits(gid: Int): Int {
        val idx = min(gid, numberOfHMetrics - 1).coerceAtLeast(0)
        return u16(data, hmtxOffset + idx * 4)
    }

    fun getAscentPx(pixelSize: Float): Float = ascent * scaleForPixelHeight(pixelSize)

    fun getDescentPx(pixelSize: Float): Float = descent * scaleForPixelHeight(pixelSize)

    fun rasterize(codePoint: Int, pixelSizeInt: Int): RasterizedGlyph {
        val cacheKey = (codePoint.toLong() shl 16) or (pixelSizeInt.toLong() and 0xFFFFL)
        glyphCache[cacheKey]?.let { return it }

        val pixelSize = pixelSizeInt.toFloat()
        val gid = getGlyphId(codePoint)
        val glyph = if (gid == 0 && codePoint > 0x20) {
            renderFallbackGlyph(codePoint, pixelSizeInt)
        } else {
            rasterizeGlyphId(gid, pixelSize)
        }
        glyphCache[cacheKey] = glyph
        return glyph
    }

    private data class Edge(
        val x0: Float,
        val y0: Float,
        val x1: Float,
        val y1: Float,
        val dir: Int, // +1 if original went downward (y0 < y1), -1 if upward
    )

    private class ContourBuilder {
        val edges = ArrayList<Edge>(64)

        fun addLine(x0: Float, y0: Float, x1: Float, y1: Float) {
            if (y0 == y1) return
            if (y0 < y1) {
                edges.add(Edge(x0, y0, x1, y1, 1))
            } else {
                edges.add(Edge(x1, y1, x0, y0, -1))
            }
        }

        fun addQuadBezier(
            x0: Float, y0: Float,
            cx: Float, cy: Float,
            x1: Float, y1: Float,
            depth: Int = 0,
        ) {
            // Flatness test: distance from control point to midpoint of chord
            val mx = (x0 + x1) * 0.5f
            val my = (y0 + y1) * 0.5f
            val dx = cx - mx
            val dy = cy - my
            if (depth >= 6 || dx * dx + dy * dy <= 0.08f) {
                addLine(x0, y0, x1, y1)
                return
            }
            val x01 = (x0 + cx) * 0.5f
            val y01 = (y0 + cy) * 0.5f
            val x12 = (cx + x1) * 0.5f
            val y12 = (cy + y1) * 0.5f
            val midX = (x01 + x12) * 0.5f
            val midY = (y01 + y12) * 0.5f
            addQuadBezier(x0, y0, x01, y01, midX, midY, depth + 1)
            addQuadBezier(midX, midY, x12, y12, x1, y1, depth + 1)
        }
    }

    private fun getGlyphRange(gid: Int): Pair<Int, Int> {
        if (gid < 0 || gid >= numGlyphs) return 0 to 0
        return if (indexToLocFormat == 0) {
            val o1 = u16(data, locaOffset + gid * 2) * 2
            val o2 = u16(data, locaOffset + (gid + 1) * 2) * 2
            (glyfOffset + o1) to (glyfOffset + o2)
        } else {
            val o1 = u32Int(data, locaOffset + gid * 4)
            val o2 = u32Int(data, locaOffset + (gid + 1) * 4)
            (glyfOffset + o1) to (glyfOffset + o2)
        }
    }

    private fun rasterizeGlyphId(gid: Int, pixelSize: Float): RasterizedGlyph {
        val scale = scaleForPixelHeight(pixelSize)
        val advancePx = getGlyphAdvanceUnits(gid) * scale
        val (start, end) = getGlyphRange(gid)
        if (end <= start || start < 0 || end > data.size) {
            return RasterizedGlyph(0, 0, 0, 0, advancePx, ByteArray(0))
        }

        val builder = ContourBuilder()
        collectGlyphEdges(gid, scale, 1f, 0f, 0f, 1f, 0f, 0f, builder, 0)
        val edges = builder.edges
        if (edges.isEmpty()) {
            return RasterizedGlyph(0, 0, 0, 0, advancePx, ByteArray(0))
        }

        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (e in edges) {
            if (e.x0 < minX) minX = e.x0
            if (e.x1 < minX) minX = e.x1
            if (e.x0 > maxX) maxX = e.x0
            if (e.x1 > maxX) maxX = e.x1
            if (e.y0 < minY) minY = e.y0
            if (e.y1 > maxY) maxY = e.y1
        }

        val ix0 = floor(minX).toInt()
        val iy0 = floor(minY).toInt()
        val ix1 = ceil(maxX).toInt()
        val iy1 = ceil(maxY).toInt()
        val w = (ix1 - ix0).coerceIn(0, 512)
        val h = (iy1 - iy0).coerceIn(0, 512)
        if (w <= 0 || h <= 0) {
            return RasterizedGlyph(0, 0, 0, 0, advancePx, ByteArray(0))
        }

        val alpha = ByteArray(w * h)
        val rowCov = FloatArray(w)
        val hitsX = FloatArray(edges.size.coerceAtLeast(16))
        val hitsD = IntArray(edges.size.coerceAtLeast(16))
        val samples = 4
        val invSamples = 1f / samples.toFloat()

        for (py in 0 until h) {
            rowCov.fill(0f)
            val baseY = iy0 + py
            for (s in 0 until samples) {
                val sy = baseY + (s + 0.5f) * invSamples
                var count = 0
                for (i in 0 until edges.size) {
                    val e = edges[i]
                    if (sy >= e.y0 && sy < e.y1) {
                        val t = (sy - e.y0) / (e.y1 - e.y0)
                        hitsX[count] = e.x0 + t * (e.x1 - e.x0) - ix0
                        hitsD[count] = e.dir
                        count++
                    }
                }
                if (count < 2) continue

                // Insertion sort by x (count is typically 2..16 per scanline -> blazing fast)
                for (i in 1 until count) {
                    val kx = hitsX[i]
                    val kd = hitsD[i]
                    var j = i - 1
                    while (j >= 0 && hitsX[j] > kx) {
                        hitsX[j + 1] = hitsX[j]
                        hitsD[j + 1] = hitsD[j]
                        j--
                    }
                    hitsX[j + 1] = kx
                    hitsD[j + 1] = kd
                }

                var winding = 0
                var spanStart = 0f
                for (i in 0 until count) {
                    val prevW = winding
                    winding += hitsD[i]
                    if (prevW == 0 && winding != 0) {
                        spanStart = hitsX[i]
                    } else if (prevW != 0 && winding == 0) {
                        val spanEnd = hitsX[i]
                        if (spanEnd > spanStart) {
                            accumulateSpan(rowCov, w, spanStart, spanEnd, invSamples)
                        }
                    }
                }
            }
            val rowOff = py * w
            for (px in 0 until w) {
                val v = (rowCov[px] * 255f + 0.5f).toInt().coerceIn(0, 255)
                alpha[rowOff + px] = v.toByte()
            }
        }

        return RasterizedGlyph(
            width = w,
            height = h,
            offsetX = ix0,
            offsetY = iy0,
            advancePx = advancePx,
            alpha = alpha,
        )
    }

    private fun accumulateSpan(rowCov: FloatArray, width: Int, xStart: Float, xEnd: Float, weight: Float) {
        val sx = xStart.coerceIn(0f, width.toFloat())
        val ex = xEnd.coerceIn(0f, width.toFloat())
        if (ex <= sx) return
        val ix0 = floor(sx).toInt()
        val ix1 = floor(ex).toInt()
        if (ix0 == ix1) {
            if (ix0 in 0 until width) {
                rowCov[ix0] += (ex - sx) * weight
            }
        } else {
            if (ix0 in 0 until width) {
                rowCov[ix0] += (ix0 + 1f - sx) * weight
            }
            val midEnd = min(ix1, width)
            for (x in (ix0 + 1).coerceAtLeast(0) until midEnd) {
                rowCov[x] += weight
            }
            if (ix1 in 0 until width) {
                rowCov[ix1] += (ex - ix1) * weight
            }
        }
    }

    private fun collectGlyphEdges(
        gid: Int,
        scale: Float,
        m00: Float, m01: Float, m10: Float, m11: Float,
        tx: Float, ty: Float,
        out: ContourBuilder,
        depth: Int,
    ) {
        if (depth > 8) return
        val (start, end) = getGlyphRange(gid)
        if (end <= start || start + 10 > data.size) return

        val numberOfContours = s16(data, start)
        if (numberOfContours >= 0) {
            parseSimpleGlyph(start, numberOfContours, scale, m00, m01, m10, m11, tx, ty, out)
        } else {
            parseCompoundGlyph(start, scale, m00, m01, m10, m11, tx, ty, out, depth)
        }
    }

    private fun parseSimpleGlyph(
        start: Int,
        numberOfContours: Int,
        scale: Float,
        m00: Float, m01: Float, m10: Float, m11: Float,
        tx: Float, ty: Float,
        out: ContourBuilder,
    ) {
        if (numberOfContours == 0) return
        var pos = start + 10
        val endPts = IntArray(numberOfContours)
        for (i in 0 until numberOfContours) {
            endPts[i] = u16(data, pos)
            pos += 2
        }
        val numPoints = endPts[numberOfContours - 1] + 1
        if (numPoints <= 0 || numPoints > 20000) return

        val instructionLength = u16(data, pos)
        pos += 2 + instructionLength
        if (pos >= data.size) return

        val flags = IntArray(numPoints)
        var i = 0
        while (i < numPoints && pos < data.size) {
            val f = data[pos++].toInt() and 0xFF
            flags[i++] = f
            if ((f and 0x08) != 0 && pos < data.size) {
                val repeatCount = data[pos++].toInt() and 0xFF
                var r = 0
                while (r < repeatCount && i < numPoints) {
                    flags[i++] = f
                    r++
                }
            }
        }

        val rawX = FloatArray(numPoints)
        var curX = 0
        for (p in 0 until numPoints) {
            val f = flags[p]
            val shortX = (f and 0x02) != 0
            val sameOrPos = (f and 0x10) != 0
            curX += when {
                shortX && sameOrPos -> if (pos < data.size) (data[pos++].toInt() and 0xFF) else 0
                shortX && !sameOrPos -> if (pos < data.size) -(data[pos++].toInt() and 0xFF) else 0
                !shortX && sameOrPos -> 0
                else -> if (pos + 1 < data.size) { val v = s16(data, pos); pos += 2; v } else 0
            }
            rawX[p] = curX.toFloat()
        }

        val rawY = FloatArray(numPoints)
        var curY = 0
        for (p in 0 until numPoints) {
            val f = flags[p]
            val shortY = (f and 0x04) != 0
            val sameOrPos = (f and 0x20) != 0
            curY += when {
                shortY && sameOrPos -> if (pos < data.size) (data[pos++].toInt() and 0xFF) else 0
                shortY && !sameOrPos -> if (pos < data.size) -(data[pos++].toInt() and 0xFF) else 0
                !shortY && sameOrPos -> 0
                else -> if (pos + 1 < data.size) { val v = s16(data, pos); pos += 2; v } else 0
            }
            rawY[p] = curY.toFloat()
        }

        // Apply transform and convert TrueType Y-up to raster Y-down
        val px = FloatArray(numPoints)
        val py = FloatArray(numPoints)
        for (p in 0 until numPoints) {
            val gx = m00 * rawX[p] + m01 * rawY[p] + tx
            val gy = m10 * rawX[p] + m11 * rawY[p] + ty
            px[p] = gx * scale
            py[p] = -gy * scale
        }

        var contourStart = 0
        for (c in 0 until numberOfContours) {
            val contourEnd = endPts[c]
            val count = contourEnd - contourStart + 1
            if (count >= 2) {
                emitContour(px, py, flags, contourStart, count, out)
            }
            contourStart = contourEnd + 1
        }
    }

    private fun emitContour(
        px: FloatArray,
        py: FloatArray,
        flags: IntArray,
        start: Int,
        count: Int,
        out: ContourBuilder,
    ) {
        val firstOn = (flags[start] and 1) != 0
        val lastIdx = start + count - 1
        val lastOn = (flags[lastIdx] and 1) != 0

        var startX: Float
        var startY: Float
        var idx: Int
        if (firstOn) {
            startX = px[start]
            startY = py[start]
            idx = 1
        } else if (lastOn) {
            startX = px[lastIdx]
            startY = py[lastIdx]
            idx = 0
        } else {
            startX = (px[lastIdx] + px[start]) * 0.5f
            startY = (py[lastIdx] + py[start]) * 0.5f
            idx = 0
        }

        var curX = startX
        var curY = startY
        var hasCtrl = false
        var ctrlX = 0f
        var ctrlY = 0f

        val limit = if (firstOn) count else if (lastOn) count - 1 else count
        for (k in idx until limit) {
            val p = start + k
            val x = px[p]
            val y = py[p]
            val onCurve = (flags[p] and 1) != 0
            if (onCurve) {
                if (hasCtrl) {
                    out.addQuadBezier(curX, curY, ctrlX, ctrlY, x, y)
                    hasCtrl = false
                } else {
                    out.addLine(curX, curY, x, y)
                }
                curX = x
                curY = y
            } else {
                if (hasCtrl) {
                    val mx = (ctrlX + x) * 0.5f
                    val my = (ctrlY + y) * 0.5f
                    out.addQuadBezier(curX, curY, ctrlX, ctrlY, mx, my)
                    curX = mx
                    curY = my
                }
                ctrlX = x
                ctrlY = y
                hasCtrl = true
            }
        }

        // Close contour back to (startX, startY)
        if (hasCtrl) {
            out.addQuadBezier(curX, curY, ctrlX, ctrlY, startX, startY)
        } else if (curX != startX || curY != startY) {
            out.addLine(curX, curY, startX, startY)
        }
    }

    private fun parseCompoundGlyph(
        start: Int,
        scale: Float,
        m00: Float, m01: Float, m10: Float, m11: Float,
        tx: Float, ty: Float,
        out: ContourBuilder,
        depth: Int,
    ) {
        var pos = start + 10
        var more = true
        while (more && pos + 4 <= data.size) {
            val flags = u16(data, pos); pos += 2
            val compGid = u16(data, pos); pos += 2

            val arg1: Int
            val arg2: Int
            if ((flags and 0x0001) != 0) {
                arg1 = s16(data, pos); pos += 2
                arg2 = s16(data, pos); pos += 2
            } else {
                arg1 = data[pos++].toInt()
                arg2 = data[pos++].toInt()
            }

            var ca = 1f
            var cb = 0f
            var cc = 0f
            var cd = 1f
            when {
                (flags and 0x0008) != 0 -> {
                    val s = s16(data, pos) / 16384f; pos += 2
                    ca = s; cd = s
                }
                (flags and 0x0040) != 0 -> {
                    ca = s16(data, pos) / 16384f; pos += 2
                    cd = s16(data, pos) / 16384f; pos += 2
                }
                (flags and 0x0080) != 0 -> {
                    ca = s16(data, pos) / 16384f; pos += 2
                    cc = s16(data, pos) / 16384f; pos += 2
                    cb = s16(data, pos) / 16384f; pos += 2
                    cd = s16(data, pos) / 16384f; pos += 2
                }
            }

            val dx = if ((flags and 0x0002) != 0) arg1.toFloat() else 0f
            val dy = if ((flags and 0x0002) != 0) arg2.toFloat() else 0f

            // Compose parent matrix M with child matrix C
            val n00 = m00 * ca + m01 * cc
            val n01 = m00 * cb + m01 * cd
            val n10 = m10 * ca + m11 * cc
            val n11 = m10 * cb + m11 * cd
            val ntx = m00 * dx + m01 * dy + tx
            val nty = m10 * dx + m11 * dy + ty

            collectGlyphEdges(compGid, scale, n00, n01, n10, n11, ntx, nty, out, depth + 1)
            more = (flags and 0x0020) != 0
        }
    }

    /**
     * Clean hollow box fallback if a rare codepoint isn't in the TTF font.
     */
    private fun renderFallbackGlyph(codePoint: Int, pixelSize: Int): RasterizedGlyph {
        val isAscii = codePoint in 0x21..0x7E
        val adv = if (isAscii) pixelSize * 0.58f else pixelSize.toFloat()
        val w = max(6, (adv * 0.72f).toInt())
        val h = max(8, (pixelSize * 0.72f).toInt())
        val border = max(1, pixelSize / 18)
        val alpha = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x < border || x >= w - border || y < border || y >= h - border) {
                    alpha[y * w + x] = 180.toByte()
                }
            }
        }
        return RasterizedGlyph(
            width = w,
            height = h,
            offsetX = max(1, (adv - w).toInt() / 2),
            offsetY = -(h + pixelSize / 12),
            advancePx = adv,
            alpha = alpha,
        )
    }

    companion object {
        private const val MAX_CACHED_GLYPHS = 4096

        /**
         * Parse a TrueType (.ttf) or TrueType Collection (.ttc) byte array.
         * Returns null if the font is unsupported (e.g., CFF-only OpenType .otf without glyf table).
         */
        fun parse(bytes: ByteArray): TrueTypeFont? {
            if (bytes.size < 16) return null
            val tag = readTag(bytes, 0)
            if (tag == "ttcf") {
                val numFonts = u32Int(bytes, 8)
                if (numFonts <= 0 || numFonts > 64) return null
                for (i in 0 until numFonts) {
                    val off = u32Int(bytes, 12 + i * 4)
                    val parsed = parseSfnt(bytes, off)
                    if (parsed != null) return parsed
                }
                return null
            }
            return parseSfnt(bytes, 0)
        }

        private fun parseSfnt(bytes: ByteArray, sfntOffset: Int): TrueTypeFont? {
            if (sfntOffset < 0 || sfntOffset + 12 > bytes.size) return null
            val scaler = u32Long(bytes, sfntOffset)
            // Must be TrueType (0x00010000 or 'true'); reject 'OTTO' (CFF)
            if (scaler != 0x00010000L && scaler != 0x74727565L) return null

            val numTables = u16(bytes, sfntOffset + 4)
            if (numTables <= 0 || sfntOffset + 12 + numTables * 16 > bytes.size) return null

            val tables = HashMap<String, Pair<Int, Int>>(numTables)
            for (i in 0 until numTables) {
                val entryOff = sfntOffset + 12 + i * 16
                val tTag = readTag(bytes, entryOff)
                val tOffset = u32Int(bytes, entryOff + 8)
                val tLen = u32Int(bytes, entryOff + 12)
                if (tOffset >= 0 && tOffset + tLen <= bytes.size) {
                    tables[tTag] = tOffset to tLen
                }
            }

            val head = tables["head"]?.first ?: return null
            val hhea = tables["hhea"]?.first ?: return null
            val maxp = tables["maxp"]?.first ?: return null
            val hmtx = tables["hmtx"]?.first ?: return null
            val loca = tables["loca"]?.first ?: return null
            val glyf = tables["glyf"]?.first ?: return null
            val cmap = tables["cmap"]?.first ?: return null

            val unitsPerEm = u16(bytes, head + 18)
            if (unitsPerEm <= 0) return null
            val indexToLocFormat = s16(bytes, head + 50)

            val ascent = s16(bytes, hhea + 4)
            val descent = s16(bytes, hhea + 6)
            val lineGap = s16(bytes, hhea + 8)
            val numberOfHMetrics = u16(bytes, hhea + 34)
            val numGlyphs = u16(bytes, maxp + 4)

            val cmapTable = parseCmap(bytes, cmap) ?: return null

            return TrueTypeFont(
                data = bytes,
                unitsPerEm = unitsPerEm,
                ascent = ascent,
                descent = descent,
                lineGap = lineGap,
                numGlyphs = numGlyphs,
                indexToLocFormat = indexToLocFormat,
                numberOfHMetrics = numberOfHMetrics,
                locaOffset = loca,
                glyfOffset = glyf,
                hmtxOffset = hmtx,
                cmapSubtable = cmapTable,
            )
        }

        private fun parseCmap(bytes: ByteArray, cmapOff: Int): CmapTable? {
            if (cmapOff + 4 > bytes.size) return null
            val numSubtables = u16(bytes, cmapOff + 2)
            var bestFormat12Off = -1
            var bestFormat4Off = -1

            for (i in 0 until numSubtables) {
                val recOff = cmapOff + 4 + i * 8
                if (recOff + 8 > bytes.size) break
                val platformId = u16(bytes, recOff)
                val encodingId = u16(bytes, recOff + 2)
                val subOff = cmapOff + u32Int(bytes, recOff + 4)
                if (subOff < 0 || subOff + 4 > bytes.size) continue
                val format = u16(bytes, subOff)
                if (format == 12 && ((platformId == 3 && encodingId == 10) || (platformId == 0 && encodingId >= 4))) {
                    bestFormat12Off = subOff
                } else if (format == 4 && ((platformId == 3 && encodingId == 1) || (platformId == 0 && encodingId == 3))) {
                    if (bestFormat4Off < 0 || platformId == 3) {
                        bestFormat4Off = subOff
                    }
                }
            }

            if (bestFormat12Off >= 0 && bestFormat12Off + 16 <= bytes.size) {
                val nGroups = u32Int(bytes, bestFormat12Off + 12)
                if (nGroups > 0 && bestFormat12Off + 16 + nGroups * 12 <= bytes.size) {
                    return CmapTable.Format12(bytes, nGroups, bestFormat12Off + 16)
                }
            }
            if (bestFormat4Off >= 0 && bestFormat4Off + 14 <= bytes.size) {
                val segCount = u16(bytes, bestFormat4Off + 6) / 2
                val endCountOff = bestFormat4Off + 14
                val startCountOff = endCountOff + segCount * 2 + 2
                val idDeltaOff = startCountOff + segCount * 2
                val idRangeOffsetOff = idDeltaOff + segCount * 2
                if (segCount > 0 && idRangeOffsetOff + segCount * 2 <= bytes.size) {
                    return CmapTable.Format4(bytes, segCount, endCountOff, startCountOff, idDeltaOff, idRangeOffsetOff)
                }
            }
            return null
        }

        private fun readTag(b: ByteArray, off: Int): String =
            String(b, off, 4, Charsets.US_ASCII)

        private fun u16(b: ByteArray, off: Int): Int =
            ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

        private fun s16(b: ByteArray, off: Int): Int =
            u16(b, off).toShort().toInt()

        private fun u32Int(b: ByteArray, off: Int): Int =
            ((b[off].toInt() and 0xFF) shl 24) or
                ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or
                (b[off + 3].toInt() and 0xFF)

        private fun u32Long(b: ByteArray, off: Int): Long =
            u32Int(b, off).toLong() and 0xFFFFFFFFL
    }
}
