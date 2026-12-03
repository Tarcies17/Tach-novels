package eu.kanade.tachiyomi.lib.novelsource

import android.app.Application
import android.content.SharedPreferences
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.lib.novelrenderer.CoverRenderer
import eu.kanade.tachiyomi.lib.novelrenderer.FontManager
import eu.kanade.tachiyomi.lib.novelrenderer.NovelBlock
import eu.kanade.tachiyomi.lib.novelrenderer.NovelChapter
import eu.kanade.tachiyomi.lib.novelrenderer.NovelPageRenderer
import eu.kanade.tachiyomi.lib.novelrenderer.PagePreset
import eu.kanade.tachiyomi.lib.novelrenderer.RenderConfig
import eu.kanade.tachiyomi.lib.novelrenderer.RenderTheme
import eu.kanade.tachiyomi.lib.novelrenderer.TextPaginator
import eu.kanade.tachiyomi.lib.novelrenderer.TrueTypeFont
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.net.URLEncoder
import java.util.Collections

/**
 * Base class for pure-client Light Novel sources running inside Tachimanga (iOS),
 * Suwayomi (JVM), and Mihon/Tachiyomi (Android).
 *
 * Converts scraped novel chapters into paginated, anti-aliased PNG pages while preserving
 * full-resolution inline illustrations in exact reading order.
 */
abstract class BaseNovelHttpSource : HttpSource(), ConfigurableSource {

    protected val preferences: SharedPreferences by lazy {
        Injekt.get<Application>().getSharedPreferences("source_$id", 0x0000)
    }

    protected val fontCacheDir: File by lazy {
        val appCache = runCatching { Injekt.get<Application>().cacheDir }.getOrNull()
        val base = if (appCache != null && (appCache.exists() || appCache.mkdirs()) && appCache.canWrite()) {
            File(appCache, "tachimanga_novel_fonts")
        } else {
            File(System.getProperty("java.io.tmpdir") ?: "/tmp", "tachimanga_novel_fonts")
        }
        base.apply { runCatching { mkdirs() } }
    }

    /**
     * Raw network client WITHOUT the virtual-page interceptor, used for scraping & font downloads.
     */
    protected open val rawClient: OkHttpClient
        get() = network.cloudflareClient

    /**
     * Client exposed to Tachimanga/Mihon with virtual page & cover PNG rendering interceptor attached.
     */
    override val client: OkHttpClient by lazy {
        rawClient.newBuilder()
            .addInterceptor(NovelRenderInterceptor())
            .build()
    }

    private data class CachedChapterPages(
        val settingsHash: String,
        val items: List<TextPaginator.NovelPageItem>,
    )

    private val chapterPageCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedChapterPages>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedChapterPages>?): Boolean {
                return size > 12
            }
        }
    )

    /**
     * Subclasses implement this to fetch and parse the full chapter content (text + illustrations).
     */
    protected abstract fun loadNovelChapter(chapter: SChapter): NovelChapter

    /**
     * Build current [RenderConfig] from user's Tachimanga source preferences.
     */
    protected fun currentRenderConfig(): RenderConfig {
        val preset = PagePreset.fromKey(preferences.getString(PREF_PAGE_PRESET, PagePreset.PHONE_PORTRAIT.key))
        val fontSize = preferences.getString(PREF_FONT_SIZE, "44")?.toIntOrNull()?.coerceIn(24, 80) ?: 44
        val lineSpacing = preferences.getString(PREF_LINE_SPACING, "1.62")?.toFloatOrNull()?.coerceIn(1.2f, 2.2f) ?: 1.62f
        val theme = RenderTheme.fromKey(preferences.getString(PREF_THEME, RenderTheme.SEPIA.key))
        val indent = preferences.getBoolean(PREF_INDENT, true)
        val headerFooter = preferences.getBoolean(PREF_HEADER_FOOTER, true)
        val fontChoice = preferences.getString(PREF_FONT_CHOICE, "lxgw") ?: "lxgw"
        val customFontUrl = preferences.getString(PREF_CUSTOM_FONT_URL, "") ?: ""

        val padH = (preset.width * 0.066f).toInt().coerceIn(48, 120)
        val padTop = if (headerFooter) 112 else 68
        val padBottom = if (headerFooter) 96 else 68

        return RenderConfig(
            pageWidth = preset.width,
            pageHeight = preset.height,
            fontSize = fontSize,
            lineSpacingFactor = lineSpacing,
            paddingHorizontal = padH,
            paddingTop = padTop,
            paddingBottom = padBottom,
            theme = theme,
            showHeaderFooter = headerFooter,
            indentParagraphs = indent,
            fontChoice = fontChoice,
            customFontUrl = customFontUrl,
        )
    }

    protected fun resolveFont(config: RenderConfig): TrueTypeFont? =
        FontManager.getFont(config, fontCacheDir, rawClient)

    override fun pageListRequest(chapter: SChapter): Request {
        // Virtual request handled cleanly without redundant HTTP calls;
        // real fetching occurs in fetchPageList/pageListParse via loadNovelChapter.
        val token = makeToken(chapter.url)
        val url = "https://$VIRTUAL_PAGE_HOST/chapter?token=$token&ch=${urlEncode(chapter.url)}&title=${urlEncode(chapter.name)}"
        return Request.Builder().url(url).build()
    }

    override fun pageListParse(response: Response): List<Page> {
        val reqUrl = response.request.url
        val chUrl = reqUrl.queryParameter("ch") ?: ""
        val chTitle = reqUrl.queryParameter("title") ?: ""
        val chapter = SChapter.create().apply {
            url = chUrl
            name = chTitle
        }
        return buildPageListForChapter(chapter)
    }

    override fun imageUrlParse(response: Response): String = ""

    private fun buildPageListForChapter(chapter: SChapter): List<Page> {
        val config = currentRenderConfig()
        val settingsHash = config.settingsHash()
        val font = resolveFont(config)
        val novelChapter = loadNovelChapter(chapter)
        val items = TextPaginator.paginate(novelChapter, font, config)

        val token = makeToken(chapter.url)
        chapterPageCache[token] = CachedChapterPages(settingsHash, items)

        val encodedCh = urlEncode(chapter.url)
        val encodedTitle = urlEncode(chapter.name)

        return items.mapIndexed { idx, item ->
            when (item) {
                is TextPaginator.NovelPageItem.RemoteImage -> {
                    // Preserve full-resolution remote illustration directly!
                    Page(idx, item.referer ?: "", item.url)
                }
                is TextPaginator.NovelPageItem.TextPage,
                is TextPaginator.NovelPageItem.EmbeddedImage -> {
                    val renderUrl = "https://$VIRTUAL_PAGE_HOST/render" +
                        "?token=$token&idx=$idx&ch=$encodedCh&title=$encodedTitle&v=$settingsHash"
                    Page(idx, "", renderUrl)
                }
            }
        }
    }

    override fun imageRequest(page: Page): Request {
        val imageUrl = page.imageUrl ?: return super.imageRequest(page)
        val referer = page.url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        val reqHeaders = if (referer != null) {
            headers.newBuilder().set("Referer", referer).build()
        } else {
            headers
        }
        return Request.Builder()
            .url(imageUrl)
            .headers(reqHeaders)
            .build()
    }

    /**
     * Build a virtual cover PNG URL rendered dynamically via [CoverRenderer].
     */
    protected fun buildVirtualCoverUrl(title: String, author: String, badge: String): String {
        return "https://$VIRTUAL_COVER_HOST/cover" +
            "?title=${urlEncode(title.take(80))}" +
            "&author=${urlEncode(author.take(40))}" +
            "&badge=${urlEncode(badge.take(32))}"
    }

    private inner class NovelRenderInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val host = request.url.host

            if (host == VIRTUAL_PAGE_HOST) {
                return when (request.url.encodedPath) {
                    "/chapter" -> {
                        // Handled inside pageListParse; return empty 200 OK without network I/O
                        Response.Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                    "/render" -> handleRenderPageRequest(request)
                    else -> chain.proceed(request)
                }
            }

            if (host == VIRTUAL_COVER_HOST) {
                return handleCoverRequest(request)
            }

            return chain.proceed(request)
        }

        private fun handleRenderPageRequest(request: Request): Response {
            val url = request.url
            val token = url.queryParameter("token").orEmpty()
            val idx = url.queryParameter("idx")?.toIntOrNull() ?: 0
            val chUrl = url.queryParameter("ch").orEmpty()
            val chTitle = url.queryParameter("title").orEmpty()

            val config = currentRenderConfig()
            val settingsHash = config.settingsHash()
            val font = resolveFont(config)

            var cached = chapterPageCache[token]
            if (cached == null || cached.settingsHash != settingsHash) {
                if (chUrl.isNotEmpty()) {
                    val chapter = SChapter.create().apply {
                        this.url = chUrl
                        this.name = chTitle
                    }
                    val novelChapter = loadNovelChapter(chapter)
                    val items = TextPaginator.paginate(novelChapter, font, config)
                    cached = CachedChapterPages(settingsHash, items)
                    chapterPageCache[token] = cached
                }
            }

            val item = cached?.items?.getOrNull(idx)
            val (bytes, mime) = when (item) {
                is TextPaginator.NovelPageItem.TextPage -> {
                    NovelPageRenderer.renderPage(item, font, config) to "image/png"
                }
                is TextPaginator.NovelPageItem.EmbeddedImage -> {
                    item.bytes to item.mimeType
                }
                else -> {
                    NovelPageRenderer.renderNoticePage(
                        title = "页面已过期",
                        messages = listOf("请下拉刷新章节列表或重新打开本章节以重新排版渲染。"),
                        font = font,
                        config = config,
                    ) to "image/png"
                }
            }

            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(bytes.toResponseBody(mime.toMediaType()))
                .build()
        }

        private fun handleCoverRequest(request: Request): Response {
            val url = request.url
            val title = url.queryParameter("title").orEmpty().ifBlank { name }
            val author = url.queryParameter("author").orEmpty()
            val badge = url.queryParameter("badge").orEmpty().ifBlank { name }
            val config = currentRenderConfig()
            val font = resolveFont(config)
            val png = CoverRenderer.renderCover(title, author, badge, font)
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(png.toResponseBody("image/png".toMediaType()))
                .build()
        }
    }

    /**
     * Converts a Jsoup HTML container element into ordered [NovelBlock]s, preserving
     * paragraphs, headings, breaks, and inline illustrations.
     */
    protected fun parseHtmlContainerToBlocks(
        container: Element,
        pageUrl: String,
        referer: String? = pageUrl,
        keepRubyReading: Boolean = false,
    ): List<NovelBlock> {
        val clone = container.clone()
        clone.select("script, style, noscript, iframe, .ads, .cgo, ins").remove()
        if (!keepRubyReading) {
            clone.select("rt, rp").remove()
        }

        val blocks = ArrayList<NovelBlock>()
        val textBuf = StringBuilder()

        fun flushTextBuf() {
            val raw = textBuf.toString()
            textBuf.clear()
            if (raw.isBlank()) return
            for (line in raw.split('\n')) {
                val cleaned = line.trim()
                if (cleaned.isNotEmpty() && !isNoiseLine(cleaned)) {
                    blocks.add(NovelBlock.Paragraph(cleaned))
                }
            }
        }

        fun walk(node: Node) {
            when (node) {
                is TextNode -> {
                    textBuf.append(node.wholeText)
                }
                is Element -> {
                    when (node.tagName().lowercase()) {
                        "br" -> textBuf.append('\n')
                        "hr" -> {
                            flushTextBuf()
                            blocks.add(NovelBlock.Separator)
                        }
                        "img" -> {
                            val imgUrl = extractImageUrl(node, pageUrl)
                            if (imgUrl != null) {
                                flushTextBuf()
                                blocks.add(NovelBlock.Image(imgUrl, referer))
                            }
                        }
                        "h1", "h2", "h3", "h4" -> {
                            flushTextBuf()
                            val t = node.text().trim()
                            if (t.isNotEmpty()) {
                                blocks.add(NovelBlock.Heading(t, level = 2))
                            }
                        }
                        "p", "div", "section", "blockquote", "li" -> {
                            flushTextBuf()
                            for (child in node.childNodes()) {
                                walk(child)
                            }
                            flushTextBuf()
                        }
                        "ruby" -> {
                            if (keepRubyReading) {
                                val base = node.ownText().ifBlank {
                                    node.select("rb").text().ifBlank {
                                        node.childNodes()
                                            .filter { it !is Element || (it.tagName() != "rt" && it.tagName() != "rp") }
                                            .joinToString("") { if (it is TextNode) it.text() else (it as Element).text() }
                                    }
                                }
                                val rt = node.select("rt").text().trim()
                                textBuf.append(if (rt.isNotEmpty()) "$base($rt)" else base)
                            } else {
                                for (child in node.childNodes()) walk(child)
                            }
                        }
                        else -> {
                            for (child in node.childNodes()) {
                                walk(child)
                            }
                        }
                    }
                }
            }
        }

        for (child in clone.childNodes()) {
            walk(child)
        }
        flushTextBuf()
        return blocks
    }

    protected fun extractImageUrl(img: Element, pageUrl: String): String? {
        val candidates = listOf(
            img.attr("data-src"),
            img.attr("data-original"),
            img.attr("data-lazy-src"),
            img.attr("src"),
        )
        for (raw in candidates) {
            val s = raw.trim()
            if (s.isEmpty()) continue
            if (s.startsWith("data:")) continue
            val lower = s.lowercase()
            if (lower.contains("sloading.svg") || lower.contains("loading.gif") || lower.contains("placeholder")) {
                continue
            }
            return resolveUrl(pageUrl, s)
        }
        return null
    }

    protected fun resolveUrl(pageUrl: String, relativeOrAbs: String): String {
        val trimmed = relativeOrAbs.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        if (trimmed.startsWith("//")) return "https:$trimmed"
        val base = pageUrl.toHttpUrlOrNull() ?: baseUrl.toHttpUrlOrNull()
        return base?.resolve(trimmed)?.toString() ?: "$baseUrl/${trimmed.trimStart('/')}"
    }

    protected open fun isNoiseLine(line: String): Boolean = false

    protected fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    private fun makeToken(chapterUrl: String): String =
        "${id}_${chapterUrl.hashCode().toUInt().toString(16)}"

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_THEME
            title = "阅读背景主题"
            entries = RenderTheme.values().map { it.displayName }.toTypedArray()
            entryValues = RenderTheme.values().map { it.key }.toTypedArray()
            setDefaultValue(RenderTheme.SEPIA.key)
            summary = "%s"
        }.let(screen::addPreference)

        ListPreference(screen.context).apply {
            key = PREF_FONT_SIZE
            title = "正文字号大小"
            entries = arrayOf("小 (36px)", "适中 (44px · 推荐)", "较大 (52px)", "大号 (60px)", "超大 (68px)")
            entryValues = arrayOf("36", "44", "52", "60", "68")
            setDefaultValue("44")
            summary = "%s"
        }.let(screen::addPreference)

        ListPreference(screen.context).apply {
            key = PREF_LINE_SPACING
            title = "行间距"
            entries = arrayOf("紧凑 (1.42x)", "舒适 (1.62x · 推荐)", "宽松 (1.85x)")
            entryValues = arrayOf("1.42", "1.62", "1.85")
            setDefaultValue("1.62")
            summary = "%s"
        }.let(screen::addPreference)

        ListPreference(screen.context).apply {
            key = PREF_PAGE_PRESET
            title = "排版页面比例"
            entries = PagePreset.values().map { it.displayName }.toTypedArray()
            entryValues = PagePreset.values().map { it.key }.toTypedArray()
            setDefaultValue(PagePreset.PHONE_PORTRAIT.key)
            summary = "%s"
        }.let(screen::addPreference)

        ListPreference(screen.context).apply {
            key = PREF_FONT_CHOICE
            title = "渲染字体"
            entries = arrayOf(
                "霞鹜文楷轻便版 · 常规 (推荐，首次自动缓存)",
                "霞鹜文楷轻便版 · 中黑 (更清晰)",
                "优先本机系统字体",
            )
            entryValues = arrayOf("lxgw", "lxgw_medium", "system")
            setDefaultValue("lxgw")
            summary = "%s"
        }.let(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = PREF_CUSTOM_FONT_URL
            title = "自定义字体直链 (.ttf)"
            dialogTitle = "自定义 TrueType 字体 URL"
            summary = "留空使用上方预设字体；可填入任意支持中文的 .ttf 字体直链"
            setDefaultValue("")
        }.let(screen::addPreference)

        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_INDENT
            title = "段落首行缩进两格"
            setDefaultValue(true)
        }.let(screen::addPreference)

        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_HEADER_FOOTER
            title = "显示页眉章节名与底部进度条"
            setDefaultValue(true)
        }.let(screen::addPreference)

        setupExtraPreferences(screen)
    }

    protected open fun setupExtraPreferences(screen: PreferenceScreen) = Unit

    companion object {
        const val VIRTUAL_PAGE_HOST = "novel-page.local"
        const val VIRTUAL_COVER_HOST = "novel-cover.local"

        private const val PREF_THEME = "novel_theme"
        private const val PREF_FONT_SIZE = "novel_font_size"
        private const val PREF_LINE_SPACING = "novel_line_spacing"
        private const val PREF_PAGE_PRESET = "novel_page_preset"
        private const val PREF_FONT_CHOICE = "novel_font_choice"
        private const val PREF_CUSTOM_FONT_URL = "novel_custom_font_url"
        private const val PREF_INDENT = "novel_indent"
        private const val PREF_HEADER_FOOTER = "novel_header_footer"
    }
}
