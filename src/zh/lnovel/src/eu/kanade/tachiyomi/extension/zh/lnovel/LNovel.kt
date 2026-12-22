package eu.kanade.tachiyomi.extension.zh.lnovel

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

class LNovel : BaseNovelHttpSource() {

    override val name = "轻小说百科"
    override val lang = "zh"
    override val supportsLatest = true

    override val baseUrl: String
        get() = preferences.getString(PREF_MIRROR, DEFAULT_MIRROR) ?: DEFAULT_MIRROR

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .set("Accept-Language", "zh-CN,zh;q=0.9,zh-TW;q=0.8")
        .set("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/books?q%5Bsorts%5D=readings_count+desc&page=$page", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseBookGrid(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/books?page=$page", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseBookGrid(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            val startPage = (page - 1) * SEARCH_BATCH_PAGES + 1
            return GET(
                "$baseUrl/books?q%5Bsorts%5D=readings_count+desc&page=$startPage&_localq=${urlEncode(trimmed)}",
                headers,
            )
        }

        var sort = "readings_count+desc"
        var status = ""
        var genre = ""
        filters.forEach { f ->
            when (f) {
                is SortFilter -> sort = f.selectedValue()
                is StatusFilter -> status = f.selectedValue()
                is GenreFilter -> genre = f.selectedValue()
                else -> Unit
            }
        }

        val sb = StringBuilder("$baseUrl/books?page=$page")
        if (sort.isNotEmpty()) sb.append("&q%5Bsorts%5D=").append(sort)
        if (status.isNotEmpty()) sb.append("&q%5Bstatus_eq%5D=").append(status)
        if (genre.isNotEmpty()) sb.append("&q%5Bgenres_id_eq%5D=").append(genre)
        return GET(sb.toString(), headers)
    }

    override fun searchMangaParse(response: Response): MangasPage {
        val reqUrl = response.request.url
        val localQuery = reqUrl.queryParameter("_localq")?.trim().orEmpty()
        if (localQuery.isEmpty()) {
            return parseBookGrid(response)
        }

        val startPage = reqUrl.queryParameter("page")?.toIntOrNull() ?: 1
        val finalUrl = reqUrl.toString()
        val firstDoc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)
        val matched = ArrayList<SManga>()
        val seen = HashSet<String>()

        var lastHasNext = collectFilteredBooks(firstDoc, finalUrl, localQuery, seen, matched)

        for (offset in 1 until SEARCH_BATCH_PAGES) {
            if (!lastHasNext) break
            val nextPageNum = startPage + offset
            val nextUrl = "$baseUrl/books?q%5Bsorts%5D=readings_count+desc&page=$nextPageNum"
            val html = fetchHtml(nextUrl) ?: break
            val doc = Jsoup.parse(html, nextUrl)
            lastHasNext = collectFilteredBooks(doc, nextUrl, localQuery, seen, matched)
        }

        val canLoadMore = lastHasNext && (startPage + SEARCH_BATCH_PAGES - 1) < MAX_SEARCH_PAGES
        return MangasPage(matched, canLoadMore)
    }

    private fun collectFilteredBooks(
        doc: Document,
        pageUrl: String,
        query: String,
        seen: MutableSet<String>,
        out: MutableList<SManga>,
    ): Boolean {
        val page = parseBookGridDoc(doc, pageUrl)
        for (m in page.mangas) {
            if (m.title.contains(query, ignoreCase = true) && seen.add(m.url)) {
                out.add(m)
            }
        }
        return page.hasNextPage
    }

    private fun parseBookGrid(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)
        return parseBookGridDoc(doc, finalUrl)
    }

    private fun parseBookGridDoc(doc: Document, pageUrl: String): MangasPage {
        val links = doc.select("main div.row.gx-2 a[href^=/books-]").ifEmpty {
            doc.select("div.row.gx-2 a[href^=/books-]")
        }
        val mangas = ArrayList<SManga>(links.size)
        val seen = HashSet<String>()

        for (a in links) {
            val href = a.attr("href").trim()
            val match = BOOK_PATH_REGEX.find(href) ?: continue
            val relUrl = "/books-${match.groupValues[1]}"
            if (!seen.add(relUrl)) continue

            val title = a.text().trim()
            if (title.isEmpty()) continue

            val cover = a.selectFirst("img")?.let { extractImageUrl(it, pageUrl) }
                ?: buildVirtualCoverUrl(title, "", "轻小说百科")

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    thumbnail_url = cover
                }
            )
        }

        val hasNext = doc.selectFirst("ul.pagination a:contains(›)") != null
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val title = doc.selectFirst("main h1, h1")?.text()?.trim().orEmpty()
        val cover = doc.selectFirst("main img[src*=/uploads/]")?.let { extractImageUrl(it, finalUrl) }
            ?: buildVirtualCoverUrl(title, "", "轻小说百科")

        var authorName: String? = null
        val genres = ArrayList<String>()
        var status = SManga.UNKNOWN

        for (dl in doc.select("main dl.row, dl.row")) {
            val dt = dl.selectFirst("dt")?.text()?.trim().orEmpty()
            val dd = dl.selectFirst("dd") ?: continue
            when {
                dt.contains("作者") -> {
                    authorName = dd.text().trim().takeIf { it.isNotEmpty() }
                }
                dt.contains("类别") || dt.contains("類別") -> {
                    for (a in dd.select("a")) {
                        val g = a.text().trim()
                        if (g.isNotEmpty() && !genres.contains(g)) genres.add(g)
                    }
                }
                dt.contains("状态") || dt.contains("狀態") -> {
                    val s = dd.text().trim()
                    status = when {
                        s.contains("完结") || s.contains("完結") -> SManga.COMPLETED
                        s.contains("连载") || s.contains("連載") -> SManga.ONGOING
                        else -> SManga.UNKNOWN
                    }
                }
            }
        }

        val descParts = ArrayList<String>()
        for (p in doc.select("main p.my-2")) {
            val t = p.text().trim()
            if (t.isNotEmpty()) descParts.add(t)
        }
        val desc = if (descParts.size > 1 && descParts[0].endsWith("轻小说。") || descParts.size > 1 && descParts[0].endsWith("輕小說。")) {
            descParts.subList(1, descParts.size).joinToString("\n")
        } else {
            descParts.joinToString("\n")
        }

        return SManga.create().apply {
            this.title = title
            this.author = authorName
            this.thumbnail_url = cover
            this.genre = genres.joinToString(", ")
            this.status = status
            this.description = desc
        }
    }

    override fun chapterListRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()

        val volItems = doc.select("#volumes .accordion-item")
        for (item in volItems) {
            val volTitle = item.selectFirst(".accordion-header")?.text()?.trim().orEmpty()
            for (a in item.select(".list-group a[href^=/chapters-]")) {
                val href = a.attr("href").trim()
                if (!seen.add(href)) continue
                val chName = a.text().trim()
                if (chName.isEmpty()) continue
                val display = if (volTitle.isNotEmpty() && !chName.startsWith(volTitle)) {
                    "$volTitle · $chName"
                } else {
                    chName
                }
                chapters.add(
                    SChapter.create().apply {
                        url = href
                        name = display
                    }
                )
            }
        }

        if (chapters.isEmpty()) {
            for (a in doc.select("main a[href^=/chapters-]")) {
                val href = a.attr("href").trim()
                if (!seen.add(href)) continue
                val chName = a.text().trim()
                if (chName.isEmpty()) continue
                chapters.add(
                    SChapter.create().apply {
                        url = href
                        name = chName
                    }
                )
            }
        }

        chapters.forEachIndexed { idx, ch -> ch.chapter_number = (idx + 1).toFloat() }
        chapters.reverse()
        return chapters
    }

    override fun loadNovelChapter(chapter: SChapter): NovelChapter {
        val fullUrl = resolveUrl(baseUrl, chapter.url)
        val html = fetchHtml(fullUrl) ?: return NovelChapter(
            chapter.name,
            listOf(NovelBlock.Paragraph("轻小说百科章节加载失败，请检查网络连接后重试。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.selectFirst("article.card h1, h1")?.text()?.trim()
            ?.ifBlank { chapter.name } ?: chapter.name

        val bodyEl = doc.selectFirst("article.card .card-body") ?: doc.getElementById("chaptersShowContent")
        val blocks = if (bodyEl != null) {
            val clean = bodyEl.clone()
            clean.select("h1, .card-header, .card-footer, script, style, img[src*=qrserver], img[src*=/auth/app/icon/]").remove()
            parseHtmlContainerToBlocks(clean, fullUrl, referer = "$baseUrl/")
        } else {
            emptyList()
        }

        if (blocks.isEmpty()) {
            return NovelChapter(
                pageTitle,
                listOf(NovelBlock.Paragraph("未能提取到本章正文内容，请点击右上角 WebView 图标检查原网页。", indent = false)),
            )
        }
        return NovelChapter(title = pageTitle, blocks = blocks)
    }

    private fun fetchHtml(url: String): String? {
        return try {
            val resp = rawClient.newCall(GET(url, headers)).execute()
            try {
                if (resp.isSuccessful) resp.body?.string() else null
            } finally {
                resp.close()
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("关键词留空时下方排序、状态与类别筛选生效"),
        SortFilter(),
        StatusFilter(),
        GenreFilter(),
    )

    private class SortFilter : Filter.Select<String>(
        "排序方式",
        arrayOf("阅读人气", "更新时间"),
    ) {
        private val keys = arrayOf("readings_count+desc", "")
        fun selectedValue(): String = keys.getOrElse(state) { "readings_count+desc" }
    }

    private class StatusFilter : Filter.Select<String>(
        "连载状态",
        arrayOf("全部", "连载中", "已完结"),
    ) {
        private val keys = arrayOf("", "ongoing", "completed")
        fun selectedValue(): String = keys.getOrElse(state) { "" }
    }

    private class GenreFilter : Filter.Select<String>(
        "小说类别",
        arrayOf(
            "全部", "校园", "爱情", "冒险", "搞笑", "奇幻", "魔法", "异界", "穿越",
            "侦探", "科幻", "后宫", "百合", "治愈", "纯爱", "异能", "恐怖", "格斗",
            "机战", "历史", "都市", "励志", "战争",
        ),
    ) {
        private val keys = arrayOf(
            "", "3", "1", "6", "10", "15", "2", "17", "18",
            "8", "4", "12", "20", "21", "24", "14", "7", "11",
            "19", "22", "13", "23", "16",
        )
        fun selectedValue(): String = keys.getOrElse(state) { "" }
    }

    override fun setupExtraPreferences(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_MIRROR
            title = "简繁站点域名"
            entries = arrayOf("lnovel.org (简体中文 · 默认)", "lnovel.tw (繁体中文)")
            entryValues = arrayOf("https://lnovel.org", "https://lnovel.tw")
            setDefaultValue(DEFAULT_MIRROR)
            summary = "%s"
        }.let(screen::addPreference)
    }

    companion object {
        private const val PREF_MIRROR = "lnovel_mirror"
        private const val DEFAULT_MIRROR = "https://lnovel.org"
        private const val SEARCH_BATCH_PAGES = 4
        private const val MAX_SEARCH_PAGES = 60

        private val BOOK_PATH_REGEX = Regex("""^/books-(\d+)""")
    }
}
