package eu.kanade.tachiyomi.extension.zh.bilinovel

import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.lib.novelrenderer.NovelBlock
import eu.kanade.tachiyomi.lib.novelrenderer.NovelChapter
import eu.kanade.tachiyomi.lib.novelsource.BaseNovelHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

class Bilinovel : BaseNovelHttpSource() {

    override val name = "哔哩轻小说"
    override val lang = "zh"
    override val supportsLatest = true

    override val baseUrl: String
        get() = preferences.getString(PREF_MIRROR, DEFAULT_MIRROR) ?: DEFAULT_MIRROR

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .set("Accept-Language", "zh-CN,zh;q=0.9,zh-TW;q=0.8")
        .set("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/top/allvisit/$page.html", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseBookList(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/top/lastupdate/$page.html", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseBookList(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            val encoded = urlEncode(trimmed)
            val url = if (page <= 1) {
                "$baseUrl/search.html?searchkey=$encoded"
            } else {
                "$baseUrl/search/${encoded}_$page.html"
            }
            return GET(url, headers)
        }

        var rank = "allvisit"
        var bunko = ""
        filters.forEach { filter ->
            when (filter) {
                is RankFilter -> rank = filter.selectedValue()
                is BunkoFilter -> bunko = filter.selectedValue()
                else -> Unit
            }
        }
        val url = if (bunko.isNotEmpty()) {
            "$baseUrl/wenku/$bunko/$page.html"
        } else {
            "$baseUrl/top/$rank/$page.html"
        }
        return GET(url, headers)
    }

    override fun searchMangaParse(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val html = response.body?.string().orEmpty()
        val doc = Jsoup.parse(html, finalUrl)

        if (doc.title().contains("搜索验证") ||
            doc.title().contains("搜索驗證") ||
            doc.selectFirst("input[name=search_challenge]") != null
        ) {
            throw Exception("哔哩轻小说需要完成一次搜索验证码（通过后 30 分钟免验证）：请点击右上角 WebView 图标完成验证后重新搜索")
        }

        // Single exact search match sometimes redirects directly to /novel/{id}.html
        if (NOVEL_DETAIL_REGEX.containsMatchIn(finalUrl) && doc.select("li.book-li").isEmpty()) {
            val manga = parseDetailDocument(doc).apply {
                url = finalUrl.removePrefix(baseUrl)
            }
            return MangasPage(listOf(manga), false)
        }
        return parseBookListDoc(doc, finalUrl)
    }

    private fun parseBookList(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)
        return parseBookListDoc(doc, finalUrl)
    }

    private fun parseBookListDoc(doc: Document, pageUrl: String): MangasPage {
        val items = doc.select("li.book-li, ol.book-ol li, .book-list li")
        val mangas = ArrayList<SManga>(items.size)
        val seen = HashSet<String>()

        for (el in items) {
            val link = el.selectFirst("a[href*=/novel/]") ?: continue
            val href = link.attr("href").trim()
            val match = NOVEL_DETAIL_REGEX.find(href) ?: continue
            val relUrl = "/novel/${match.groupValues[1]}.html"
            if (!seen.add(relUrl)) continue

            val title = el.selectFirst("h4.book-title, .book-title, h3 a, .title")?.text()?.trim()
                ?: link.attr("title").trim().ifBlank { link.text().trim() }
            if (title.isEmpty()) continue

            val img = el.selectFirst("img")
            val cover = img?.let { extractCover(it, pageUrl) }

            val author = el.selectFirst(".book-author")?.ownText()?.trim()
                ?: el.selectFirst(".book-author")?.text()?.trim()

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    thumbnail_url = cover
                    this.author = author?.removePrefix("作者：")?.trim()
                }
            )
        }

        val hasNext = doc.selectFirst("a.next, .pagelink a.next, a:contains(下一页), a:contains(下一頁)") != null ||
            mangas.size >= 18
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val doc = Jsoup.parse(response.body?.string().orEmpty(), response.request.url.toString())
        return parseDetailDocument(doc)
    }

    private fun parseDetailDocument(doc: Document): SManga {
        val title = doc.selectFirst("meta[property=og:novel:book_name]")?.attr("content")?.trim()
            ?: doc.selectFirst("h1.book-title, h1")?.text()?.trim()
            ?: ""
        val author = doc.selectFirst("meta[property=og:novel:author]")?.attr("content")?.trim()
            ?: doc.selectFirst(".authorname a, .book-rand-a a")?.text()?.trim()
        val illustrator = doc.selectFirst(".illname a")?.ownText()?.trim()
            ?: doc.selectFirst(".illname ruby")?.ownText()?.trim()
        val cover = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()
            ?.takeIf { it.isNotBlank() && !it.contains("book-cover-no") }
            ?: doc.selectFirst(".book-cover img, img.book-cover")?.let { extractCover(it, doc.location()) }

        val statusText = doc.selectFirst("meta[property=og:novel:status]")?.attr("content")?.trim()
            ?: doc.select(".book-meta").text()
        val status = when {
            statusText.contains("完结") || statusText.contains("完結") || statusText.contains("完本") -> SManga.COMPLETED
            statusText.contains("连载") || statusText.contains("連載") -> SManga.ONGOING
            else -> SManga.UNKNOWN
        }

        val genres = doc.select(".tag-small-group a, .tag-small a")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val summary = doc.selectFirst("#bookSummary content")?.text()?.trim()
            ?: doc.selectFirst("#bookSummary")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()
            ?: ""

        return SManga.create().apply {
            this.title = title
            this.author = author
            this.artist = illustrator
            this.thumbnail_url = cover
            this.status = status
            this.genre = genres.joinToString(", ")
            this.description = summary
        }
    }

    override fun chapterListRequest(manga: SManga): Request {
        val catalogPath = manga.url.replace(Regex("\\.html$"), "/catalog")
        return GET(resolveUrl(baseUrl, catalogPath), headers)
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)
        val elements = doc.select("#catelogX li.chapter-li, #volumes li, .chapter-list li")

        val chapters = ArrayList<SChapter>()
        var currentVolume = ""
        var lastRealHref: String? = null
        var pendingSteps = 0

        for (li in elements) {
            if (li.hasClass("volume-cover")) continue
            if (li.hasClass("chapter-bar") || li.selectFirst("h3") != null) {
                currentVolume = li.text().trim()
                continue
            }

            val a = li.selectFirst("a") ?: continue
            val href = a.attr("href").trim()
            val chTitle = a.text().trim()
            if (chTitle.isEmpty()) continue
            if (href.contains("/vol_")) continue

            val fullName = if (currentVolume.isNotEmpty() && !chTitle.startsWith(currentVolume)) {
                "$currentVolume · $chTitle"
            } else {
                chTitle
            }

            if (href.startsWith("javascript:cid", ignoreCase = true)) {
                if (lastRealHref != null) {
                    pendingSteps++
                    chapters.add(
                        SChapter.create().apply {
                            url = "$lastRealHref#step=$pendingSteps"
                            name = fullName
                        }
                    )
                }
                continue
            }

            if (CHAPTER_URL_REGEX.containsMatchIn(href)) {
                val rel = if (href.startsWith("http")) {
                    href.substringAfter(".com")
                } else {
                    href
                }
                lastRealHref = rel
                pendingSteps = 0
                chapters.add(
                    SChapter.create().apply {
                        url = rel
                        name = fullName
                    }
                )
            }
        }

        // Assign ascending chapter numbers then reverse so newest is first (Tachiyomi convention)
        chapters.forEachIndexed { idx, ch ->
            ch.chapter_number = (idx + 1).toFloat()
        }
        chapters.reverse()
        return chapters
    }

    override fun loadNovelChapter(chapter: SChapter): NovelChapter {
        var rawUrl = chapter.url
        var steps = 0
        if (rawUrl.contains("#step=")) {
            steps = rawUrl.substringAfter("#step=").toIntOrNull() ?: 0
            rawUrl = rawUrl.substringBefore("#step=")
        }

        var currentUrl = resolveUrl(baseUrl, rawUrl)
        var referer = "$baseUrl/"

        // Resolve hidden javascript:cid(0) chapter by stepping via ReadParams.url_next
        repeat(steps) {
            val html = fetchHtml(currentUrl, referer) ?: return errorChapter(chapter.name, "无法加载前置章节以解析下一话链接，请尝试切换镜像或在 WebView 中打开。")
            val next = extractReadParam(html, "url_next")
            if (next.isNullOrBlank() || !CHAPTER_URL_REGEX.containsMatchIn(next)) {
                return errorChapter(chapter.name, "该隐藏章节的跳转链接暂不可用，建议切换至「tw.linovelib.com」镜像或稍后重试。")
            }
            referer = currentUrl
            currentUrl = resolveUrl(baseUrl, next)
        }

        val chapterId = CHAPTER_ID_REGEX.find(currentUrl)?.groupValues?.get(1)
        val allBlocks = ArrayList<NovelBlock>()
        val visited = HashSet<String>()
        var pageTitle = chapter.name

        for (subPage in 1..MAX_SUBPAGES) {
            if (!visited.add(currentUrl)) break
            val html = fetchHtml(currentUrl, referer) ?: break
            val doc = Jsoup.parse(html, currentUrl)

            if (subPage == 1) {
                val h1 = doc.selectFirst("h1#atitle, h1.title, h1")?.text()?.trim()
                if (!h1.isNullOrBlank()) pageTitle = h1
            }

            val contentEl = doc.selectFirst("#acontent, #TextContent, .read-content")
            if (contentEl != null) {
                contentEl.select(".dag, .cgo, .adv, ins, script, style, img[src*=aspx.homes], img[src*=720-150]").remove()
                allBlocks.addAll(parseHtmlContainerToBlocks(contentEl, currentUrl, referer = "$baseUrl/"))
            }

            val nextUrl = extractReadParam(html, "url_next") ?: break
            val isContinuation = chapterId != null &&
                (nextUrl.contains("/${chapterId}_") || nextUrl.contains("${chapterId}_"))
            if (!isContinuation) break

            referer = currentUrl
            currentUrl = resolveUrl(baseUrl, nextUrl)
        }

        if (allBlocks.isEmpty()) {
            return errorChapter(
                pageTitle,
                "本章正文加载失败或触发了站点防刷限制。请点击右上角 WebView 图标打开网页通过验证，或在源设置中切换至「tw.linovelib.com」镜像后重试。",
            )
        }

        return NovelChapter(title = pageTitle, blocks = allBlocks)
    }

    private fun fetchHtml(url: String, referer: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .headers(headers.newBuilder().set("Referer", referer).build())
                .build()
            val resp = rawClient.newCall(req).execute()
            try {
                if (resp.isSuccessful) resp.body?.string() else null
            } finally {
                resp.close()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractReadParam(html: String, key: String): String? {
        val regex = Regex("""$key\s*:\s*['"]([^'"]+)['"]""")
        return regex.find(html)?.groupValues?.get(1)?.trim()
    }

    private fun extractCover(img: org.jsoup.nodes.Element, pageUrl: String): String? {
        val candidates = listOf(img.attr("data-src"), img.attr("data-original"), img.attr("src"))
        for (c in candidates) {
            val s = c.trim()
            if (s.isEmpty() || s.contains("book-cover-no") || s.startsWith("data:")) continue
            return resolveUrl(pageUrl, s)
        }
        return null
    }

    override fun isNoiseLine(line: String): Boolean {
        return line.contains("內容加載失敗") ||
            line.contains("内容加载失败") ||
            line.contains("請刷新或更換瀏覽器") ||
            line.contains("请刷新或更换浏览器") ||
            line.contains("本章未完") ||
            line.startsWith("铅笔小说")
    }

    private fun errorChapter(title: String, msg: String): NovelChapter =
        NovelChapter(title, listOf(NovelBlock.Paragraph(msg, indent = false)))

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("搜索关键词为空时，下方榜单/文库筛选生效"),
        RankFilter(),
        BunkoFilter(),
    )

    private class RankFilter : Filter.Select<String>(
        "排行榜",
        arrayOf("总点击榜", "月点击榜", "周点击榜", "总推荐榜", "最近更新", "新书榜", "完结榜"),
    ) {
        private val keys = arrayOf("allvisit", "monthvisit", "weekvisit", "allvote", "lastupdate", "postdate", "finish")
        fun selectedValue(): String = keys.getOrElse(state) { "allvisit" }
    }

    private class BunkoFilter : Filter.Select<String>(
        "按文库筛选",
        arrayOf(
            "全部 (使用上方榜单)",
            "电击文库",
            "富士见文库",
            "角川文库",
            "MF文库J",
            "Fami通文库",
            "GA文库",
            "HJ文库",
            "一迅社",
            "集英社",
            "小学馆",
            "讲谈社",
            "少女文库",
        ),
    ) {
        private val keys = arrayOf(
            "",
            "dengekibunko",
            "fujimishobobunko",
            "kadokawabunko",
            "mfbunkoj",
            "famitsubunko",
            "gagraphicbunko",
            "hjbunko",
            "ichijinsha",
            "shueisha",
            "shogakukan",
            "kodansha",
            "shojobunko",
        )
        fun selectedValue(): String = keys.getOrElse(state) { "" }
    }

    override fun setupExtraPreferences(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_MIRROR
            title = "哔哩轻小说站点镜像"
            entries = arrayOf(
                "www.bilinovel.com (简体 · 推荐 · 无 CF 盾)",
                "www.bilinovel.net (简体备用 · 无 CF 盾)",
                "tw.linovelib.com (繁体备用 · 无 CF 盾)",
                "www.linovelib.com (简体桌面站)",
            )
            entryValues = arrayOf(
                "https://www.bilinovel.com",
                "https://www.bilinovel.net",
                "https://tw.linovelib.com",
                "https://www.linovelib.com",
            )
            setDefaultValue(DEFAULT_MIRROR)
            summary = "%s"
        }.let(screen::addPreference)
    }

    companion object {
        private const val PREF_MIRROR = "bilinovel_mirror"
        private const val DEFAULT_MIRROR = "https://www.bilinovel.com"
        private const val MAX_SUBPAGES = 20

        private val NOVEL_DETAIL_REGEX = Regex("""/novel/(\d+)\.html""")
        private val CHAPTER_URL_REGEX = Regex("""/novel/\d+/\d+(?:_\d+)?\.html""")
        private val CHAPTER_ID_REGEX = Regex("""/novel/\d+/(\d+)(?:_\d+)?\.html""")
    }
}
