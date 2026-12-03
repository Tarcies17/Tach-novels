package eu.kanade.tachiyomi.lib.novelrenderer

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * 100% pure-Kotlin/JVM PNG encoder (zero android.graphics, zero java.awt).
 * Uses 8-bit indexed palette PNG (colorType = 3) for ultra-fast, tiny,
 * universally compatible anti-aliased text pages on iOS Tachimanga, Suwayomi, and Android Mihon.
 */
object PngEncoder {
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )

    /**
     * Build a 256-entry RGB palette (768 bytes) for a [RenderTheme]:
     *  - 0..223: 224 smooth anti-aliased levels from bgRgb -> textRgb
     *  - 224..247: 24 smooth anti-aliased levels from bgRgb -> mutedRgb (header, footer, dividers)
     *  - 248..255: 8 smooth anti-aliased levels from bgRgb -> accentRgb (progress bar, title bar)
     */
    fun buildThemePalette(theme: RenderTheme): ByteArray {
        val pal = ByteArray(256 * 3)
        fillRamp(pal, 0, 224, theme.bgRgb, theme.textRgb)
        fillRamp(pal, 224, 24, theme.bgRgb, theme.mutedRgb)
        fillRamp(pal, 248, 8, theme.bgRgb, theme.accentRgb)
        return pal
    }

    private fun fillRamp(pal: ByteArray, startIdx: Int, count: Int, rgb0: Int, rgb1: Int) {
        val r0 = (rgb0 shr 16) and 0xFF
        val g0 = (rgb0 shr 8) and 0xFF
        val b0 = rgb0 and 0xFF
        val r1 = (rgb1 shr 16) and 0xFF
        val g1 = (rgb1 shr 8) and 0xFF
        val b1 = rgb1 and 0xFF
        val denom = (count - 1).coerceAtLeast(1)
        for (i in 0 until count) {
            val o = (startIdx + i) * 3
            pal[o] = (r0 + (r1 - r0) * i / denom).toByte()
            pal[o + 1] = (g0 + (g1 - g0) * i / denom).toByte()
            pal[o + 2] = (b0 + (b1 - b0) * i / denom).toByte()
        }
    }

    /**
     * Encodes an 8-bit indexed image [pixels] (length = width * height) with [paletteRgb] (length = 768)
     * into a standard PNG byte array.
     */
    fun encodePalettePng(width: Int, height: Int, pixels: ByteArray, paletteRgb: ByteArray): ByteArray {
        require(pixels.size == width * height) { "Invalid pixel buffer size" }
        require(paletteRgb.size % 3 == 0 && paletteRgb.size in 3..768) { "Invalid palette size" }

        val out = ByteArrayOutputStream(width * height / 8 + 1024)
        out.write(PNG_SIGNATURE)

        // IHDR
        val ihdr = ByteArrayOutputStream(13)
        DataOutputStream(ihdr).apply {
            writeInt(width)
            writeInt(height)
            writeByte(8) // bit depth: 8
            writeByte(3) // color type: indexed-color (palette)
            writeByte(0) // compression method: deflate
            writeByte(0) // filter method: adaptive
            writeByte(0) // interlace: none
        }
        writeChunk(out, "IHDR", ihdr.toByteArray())

        // PLTE
        writeChunk(out, "PLTE", paletteRgb)

        // IDAT (filter type 0 per row, compressed with Deflater.BEST_SPEED for snappy rendering)
        val idat = compressIndexedScanlines(width, height, pixels)
        writeChunk(out, "IDAT", idat)

        // IEND
        writeChunk(out, "IEND", ByteArray(0))

        return out.toByteArray()
    }

    /**
     * Encodes a 24-bit RGB image [rgbPixels] (length = width * height * 3) into a PNG byte array.
     * Useful for dynamic book covers with gradients.
     */
    fun encodeRgbPng(width: Int, height: Int, rgbPixels: ByteArray): ByteArray {
        require(rgbPixels.size == width * height * 3) { "Invalid RGB pixel buffer size" }

        val out = ByteArrayOutputStream(width * height / 4 + 1024)
        out.write(PNG_SIGNATURE)

        val ihdr = ByteArrayOutputStream(13)
        DataOutputStream(ihdr).apply {
            writeInt(width)
            writeInt(height)
            writeByte(8) // bit depth
            writeByte(2) // color type: Truecolor RGB
            writeByte(0)
            writeByte(0)
            writeByte(0)
        }
        writeChunk(out, "IHDR", ihdr.toByteArray())

        val stride = width * 3
        val deflater = Deflater(Deflater.BEST_SPEED)
        val compressed = ByteArrayOutputStream(width * height / 4)
        val rowBuf = ByteArray(stride + 1)
        val outBuf = ByteArray(16384)
        try {
            for (y in 0 until height) {
                rowBuf[0] = 0 // filter: None
                System.arraycopy(rgbPixels, y * stride, rowBuf, 1, stride)
                deflater.setInput(rowBuf)
                while (!deflater.needsInput()) {
                    val n = deflater.deflate(outBuf)
                    if (n > 0) compressed.write(outBuf, 0, n)
                }
            }
            deflater.finish()
            while (!deflater.finished()) {
                val n = deflater.deflate(outBuf)
                if (n > 0) compressed.write(outBuf, 0, n)
            }
        } finally {
            deflater.end()
        }
        writeChunk(out, "IDAT", compressed.toByteArray())
        writeChunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun compressIndexedScanlines(width: Int, height: Int, pixels: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_SPEED)
        val compressed = ByteArrayOutputStream((width * height / 12).coerceAtLeast(4096))
        val rowBuf = ByteArray(width + 1)
        val outBuf = ByteArray(16384)
        try {
            for (y in 0 until height) {
                rowBuf[0] = 0 // filter: None (fast and ideal for flat-background indexed text)
                System.arraycopy(pixels, y * width, rowBuf, 1, width)
                deflater.setInput(rowBuf)
                while (!deflater.needsInput()) {
                    val n = deflater.deflate(outBuf)
                    if (n > 0) compressed.write(outBuf, 0, n)
                }
            }
            deflater.finish()
            while (!deflater.finished()) {
                val n = deflater.deflate(outBuf)
                if (n > 0) compressed.write(outBuf, 0, n)
            }
        } finally {
            deflater.end()
        }
        return compressed.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        writeIntBE(out, data.size)
        out.write(typeBytes)
        if (data.isNotEmpty()) {
            out.write(data)
        }
        val crc = CRC32()
        crc.update(typeBytes)
        if (data.isNotEmpty()) {
            crc.update(data)
        }
        writeIntBE(out, crc.value.toInt())
    }

    private fun writeIntBE(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }
}
