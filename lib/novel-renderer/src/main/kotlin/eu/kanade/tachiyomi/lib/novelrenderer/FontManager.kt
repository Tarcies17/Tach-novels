package eu.kanade.tachiyomi.lib.novelrenderer

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Multi-tier CJK TrueType font manager.
 * Resolution order:
 *  1. In-memory cache (instant, shared across all pages)
 *  2. Custom font URL or local file path configured by user
 *  3. On-disk cached TTF in app cacheDir / java.io.tmpdir
 *  4. System TrueType (glyf) CJK fonts if readable (when fontChoice == "system" or offline fallback)
 *  5. Automatic one-time download of open-source CJK TrueType font (LXGW WenKai Lite) from reliable CDNs
 */
object FontManager {
    private val loadedFonts = ConcurrentHashMap<String, TrueTypeFont>()
    private val downloadLocks = ConcurrentHashMap<String, Any>()

    // Verified TrueType (glyf) open-source CJK fonts covering Simplified/Traditional Chinese & Japanese
    private val FONT_PRESETS: Map<String, Pair<String, List<String>>> = mapOf(
        "lxgw" to (
            "lxgw-wenkai-lite-regular.ttf" to listOf(
                "https://cdn.jsdelivr.net/gh/lxgw/LxgwWenKai-Lite@main/fonts/TTF/LXGWWenKaiLite-Regular.ttf",
                "https://fastly.jsdelivr.net/gh/lxgw/LxgwWenKai-Lite@main/fonts/TTF/LXGWWenKaiLite-Regular.ttf",
                "https://raw.githubusercontent.com/lxgw/LxgwWenKai-Lite/main/fonts/TTF/LXGWWenKaiLite-Regular.ttf",
            )
            ),
        "lxgw_medium" to (
            "lxgw-wenkai-lite-medium.ttf" to listOf(
                "https://cdn.jsdelivr.net/gh/lxgw/LxgwWenKai-Lite@main/fonts/TTF/LXGWWenKaiLite-Medium.ttf",
                "https://fastly.jsdelivr.net/gh/lxgw/LxgwWenKai-Lite@main/fonts/TTF/LXGWWenKaiLite-Medium.ttf",
                "https://raw.githubusercontent.com/lxgw/LxgwWenKai-Lite/main/fonts/TTF/LXGWWenKaiLite-Medium.ttf",
            )
            ),
    )

    private val SYSTEM_CJK_TTF_CANDIDATES = listOf(
        // Windows
        "C:\\Windows\\Fonts\\Deng.ttf",
        "C:\\Windows\\Fonts\\msyh.ttc",
        "C:\\Windows\\Fonts\\simhei.ttf",
        "C:\\Windows\\Fonts\\simsun.ttc",
        // Android
        "/system/fonts/DroidSansFallback.ttf",
        "/system/fonts/NotoSansSC-Regular.ttf",
        "/system/fonts/NotoSerifCJK-Regular.ttc",
        // macOS / iOS (only glyf-based ones will pass TrueTypeFont.parse)
        "/System/Library/Fonts/STHeiti Light.ttc",
        "/System/Library/Fonts/STHeiti Medium.ttc",
        "/System/Library/Fonts/Supplemental/Songti.ttc",
        "/System/Library/Fonts/Supplemental/Arial Unicode.ttf",
        // Linux
        "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
        "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
        "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
        "/usr/share/fonts/truetype/noto/NotoSansSC-Regular.ttf",
    )

    fun registerFont(key: String, font: TrueTypeFont) {
        loadedFonts[key] = font
    }

    fun getFont(
        config: RenderConfig,
        cacheDir: File?,
        client: OkHttpClient?,
    ): TrueTypeFont? {
        val custom = config.customFontUrl.trim()
        val cacheKey = if (custom.isNotEmpty()) "custom:$custom" else "preset:${config.fontChoice}"
        loadedFonts[cacheKey]?.let { return it }

        val lock = downloadLocks.computeIfAbsent(cacheKey) { Any() }
        synchronized(lock) {
            loadedFonts[cacheKey]?.let { return it }

            // 1. Custom local file or URL
            if (custom.isNotEmpty()) {
                val customFont = loadCustomFont(custom, cacheDir, client)
                if (customFont != null) {
                    loadedFonts[cacheKey] = customFont
                    return customFont
                }
            }

            // 2. If user specifically prefers system font first
            if (config.fontChoice == "system") {
                findSystemCjkFont()?.let {
                    loadedFonts[cacheKey] = it
                    return it
                }
            }

            // 3. Preset font (disk cache -> CDN download)
            val preset = FONT_PRESETS[config.fontChoice] ?: FONT_PRESETS["lxgw"]!!
            val (fileName, urls) = preset
            val cachedFile = resolveCacheFile(cacheDir, fileName)

            if (cachedFile != null && cachedFile.exists() && cachedFile.length() > 100_000L) {
                try {
                    val parsed = TrueTypeFont.parse(cachedFile.readBytes())
                    if (parsed != null) {
                        loadedFonts[cacheKey] = parsed
                        return parsed
                    }
                } catch (_: Throwable) {
                    runCatching { cachedFile.delete() }
                }
            }

            if (client != null) {
                for (url in urls) {
                    val bytes = downloadFontBytes(client, url) ?: continue
                    val parsed = TrueTypeFont.parse(bytes) ?: continue
                    if (cachedFile != null) {
                        runCatching {
                            cachedFile.parentFile?.mkdirs()
                            val tmp = File(cachedFile.parentFile, "$fileName.tmp")
                            tmp.writeBytes(bytes)
                            if (!tmp.renameTo(cachedFile)) {
                                cachedFile.writeBytes(bytes)
                                tmp.delete()
                            }
                        }
                    }
                    loadedFonts[cacheKey] = parsed
                    return parsed
                }
            }

            // 4. Offline fallback: try system CJK TrueType fonts
            findSystemCjkFont()?.let {
                loadedFonts[cacheKey] = it
                return it
            }

            return null
        }
    }

    private fun loadCustomFont(custom: String, cacheDir: File?, client: OkHttpClient?): TrueTypeFont? {
        if (!custom.startsWith("http://", ignoreCase = true) &&
            !custom.startsWith("https://", ignoreCase = true)
        ) {
            val f = File(custom)
            if (f.exists() && f.isFile && f.canRead()) {
                return runCatching { TrueTypeFont.parse(f.readBytes()) }.getOrNull()
            }
            return null
        }

        val hashName = "custom_${custom.hashCode().toUInt().toString(16)}.ttf"
        val cachedFile = resolveCacheFile(cacheDir, hashName)
        if (cachedFile != null && cachedFile.exists() && cachedFile.length() > 10_000L) {
            runCatching { TrueTypeFont.parse(cachedFile.readBytes()) }.getOrNull()?.let { return it }
        }
        if (client != null) {
            val bytes = downloadFontBytes(client, custom) ?: return null
            val parsed = TrueTypeFont.parse(bytes) ?: return null
            if (cachedFile != null) {
                runCatching {
                    cachedFile.parentFile?.mkdirs()
                    cachedFile.writeBytes(bytes)
                }
            }
            return parsed
        }
        return null
    }

    private fun findSystemCjkFont(): TrueTypeFont? {
        for (path in SYSTEM_CJK_TTF_CANDIDATES) {
            val f = File(path)
            if (!f.exists() || !f.isFile || !f.canRead()) continue
            val parsed = runCatching { TrueTypeFont.parse(f.readBytes()) }.getOrNull()
            if (parsed != null && parsed.hasGlyph('的'.code) && parsed.hasGlyph('あ'.code)) {
                return parsed
            }
        }
        return null
    }

    private fun resolveCacheFile(cacheDir: File?, fileName: String): File? {
        val dir = cacheDir ?: run {
            val tmp = System.getProperty("java.io.tmpdir") ?: return null
            File(tmp, "tachimanga_novel_fonts")
        }
        return runCatching {
            if (!dir.exists()) dir.mkdirs()
            File(dir, fileName)
        }.getOrNull()
    }

    private fun downloadFontBytes(client: OkHttpClient, url: String): ByteArray? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                if (bytes.size < 32_000) return null
                bytes
            }
        } catch (_: Throwable) {
            null
        }
    }
}
