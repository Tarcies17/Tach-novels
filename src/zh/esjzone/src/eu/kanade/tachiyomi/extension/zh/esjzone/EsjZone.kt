package eu.kanade.tachiyomi.extension.zh.esjzone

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
import org.jsoup.nodes.Element

class EsjZone : BaseNovelHttpSource() {

    override val name = "ESJ Zone"
    override val lang = "zh"
    override val supportsLatest = true

    override val baseUrl: String
        get() = preferences.getString(PREF_MIRROR, DEFAULT_MIRROR) ?: DEFAULT_MIRROR

    override fun headersBuilder(): Headers.Builder = Headers.Builder()
        .add("User-Agent", DESKTOP_UA)
        .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .add("Accept-Language", "zh-TW,zh;q=0.9,zh-CN;q=0.8")
        .add("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/list-11/$page.html", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseCardList(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/list-12/$page.html", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseCardList(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            val encoded = urlEncode(trimmed)
            return GET("$baseUrl/tags/$encoded/$page.html", headers)
        }

        var category = "1"
        var sort = "1"
        filters.forEach { f ->
            when (f) {
                is CategoryFilter -> category = f.selectedValue()
                is SortFilter -> sort = f.selectedValue()
                else -> Unit
            }
        }
        return GET("$baseUrl/list-$category$sort/$page.html", headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseCardList(response)

    private fun parseCardList(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)
        val cards = doc.select("div.card.mb-30")
        val mangas = ArrayList<SManga>(cards.size)
        val seen = HashSet<String>()

        for (card in cards) {
            val link = card.selectFirst("a.card-img-tiles[href*=/detail/], a[href*=/detail/]") ?: continue
            val href = link.attr("href").trim()
            val relUrl = if (href.startsWith("http")) "/" + href.substringAfter("://").substringAfter("/") else href
            if (!seen.add(relUrl)) continue

            val title = card.selectFirst(".card-title a")?.text()?.trim()
                ?: card.attr("title").trim()
            if (title.isEmpty()) continue

            val cover = card.selectFirst(".lazyload")?.attr("data-src")?.trim()
                ?.takeIf { it.isNotEmpty() && !it.contains("empty.jpg") }
                ?: card.selectFirst("img")?.let { extractImageUrl(it, finalUrl) }

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    thumbnail_url = cover?.let { resolveUrl(finalUrl, it) }
                }
            )
        }

        // ESJZone renders 40 items per page; pagination also rendered via JS or .pagination
        val hasNext = mangas.size >= 36
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val title = doc.selectFirst("h2.p-t-10, .book-detail h2")?.text()?.trim().orEmpty()
        val cover = doc.selectFirst(".product-gallery img")?.let { extractImageUrl(it, finalUrl) }

        var author: String? = null
        var status = SManga.ONGOING
        for (li in doc.select(".book-detail li")) {
            val text = li.text().trim()
            if (text.contains("作者")) {
                author = li.selectFirst("a")?.text()?.trim()
                    ?: text.substringAfter(":").substringAfter("：").trim()
            }
            if (text.contains("完結") || text.contains("完结")) {
                status = SManga.COMPLETED
            }
        }

        val genres = doc.select(".widget-tags a, section.widget-tags a")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val desc = doc.selectFirst("#details .description, .description")?.text()?.trim().orEmpty()

        return SManga.create().apply {
            this.title = title
            this.author = author
            this.thumbnail_url = cover
            this.status = status
            this.genre = genres.joinToString(", ")
            this.description = desc
        }
    }

    override fun chapterListRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)
        val container = doc.getElementById("chapterList") ?: return emptyList()

        val rawChapters = ArrayList<Pair<Long, SChapter>>()
        val seenUrls = HashSet<String>()

        fun addLink(a: Element, volumePrefix: String) {
            val href = a.attr("href").trim()
            if (href.isEmpty() || href == "#" || href.startsWith("javascript:")) return
            val fullUrl = resolveUrl(finalUrl, href)
            if (!seenUrls.add(fullUrl)) return

            val chTitle = a.attr("data-title").trim().ifBlank { a.text().trim() }
            if (chTitle.isEmpty()) return

            val displayName = if (volumePrefix.isNotEmpty() && !chTitle.startsWith(volumePrefix)) {
                "$volumePrefix · $chTitle"
            } else {
                chTitle
            }

            // Store relative path for ESJ internal links so mirror switching works seamlessly
            val storedUrl = if (fullUrl.contains("/forum/")) {
                "/" + fullUrl.substringAfter("://").substringAfter("/")
            } else {
                fullUrl
            }
            val forumId = FORUM_ID_REGEX.find(fullUrl)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

            rawChapters.add(
                forumId to SChapter.create().apply {
                    url = storedUrl
                    name = displayName
                }
            )
        }

        var currentHeading = ""
        for (child in container.children()) {
            when (child.tagName().lowercase()) {
                "details" -> {
                    val volTitle = child.selectFirst("summary")?.text()?.trim().orEmpty()
                    for (a in child.select("a[href]")) {
                        addLink(a, volTitle)
                    }
                }
                "a" -> addLink(child, currentHeading)
                "p", "h2", "h3", "h4", "strong", "b" -> {
                    val innerLinks = child.select("a[href]")
                    if (innerLinks.isNotEmpty()) {
                        for (a in innerLinks) addLink(a, currentHeading)
                    } else {
                        val headingText = child.text().trim()
                        if (headingText.isNotEmpty() && headingText.length <= 60) {
                            currentHeading = headingText
                        }
                    }
                }
                else -> {
                    for (a in child.select("a[href]")) {
                        addLink(a, currentHeading)
                    }
                }
            }
        }

        if (rawChapters.isEmpty()) return emptyList()

        // ESJZone authors sometimes list chapters newest-first and sometimes oldest-first.
        // Detect order via forum post IDs so Tachiyomi always receives newest-first cleanly.
        val validIds = rawChapters.map { it.first }.filter { it > 0L }
        val isAscending = validIds.size >= 2 && validIds.first() < validIds.last()
        val ordered = if (isAscending) {
            rawChapters.map { it.second }.also { list ->
                list.forEachIndexed { idx, ch -> ch.chapter_number = (idx + 1).toFloat() }
            }.reversed()
        } else {
            val total = rawChapters.size
            rawChapters.mapIndexed { idx, pair ->
                pair.second.apply { chapter_number = (total - idx).toFloat() }
            }
        }

        return ordered
    }

    override fun loadNovelChapter(chapter: SChapter): NovelChapter {
        val fullUrl = resolveUrl(baseUrl, chapter.url)
        val html = try {
            rawClient.newCall(GET(fullUrl, headers)).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        } catch (_: Throwable) {
            null
        } ?: return NovelChapter(
            chapter.name,
            listOf(NovelBlock.Paragraph("章节页面加载失败，请检查网络连接或在源设置中切换 ESJ Zone 镜像域名（esjzone.cc / esjzone.one）。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.selectFirst("h2")?.text()?.trim()?.ifBlank { chapter.name } ?: chapter.name

        val contentEl = doc.selectFirst("div.forum-content, .forum-content, article.entry-content, .entry-content")
        val blocks = if (contentEl != null) {
            parseHtmlContainerToBlocks(contentEl, fullUrl, referer = "$baseUrl/")
        } else {
            emptyList()
        }

        if (blocks.isEmpty()) {
            val notice = if (html.contains("請先登入") || html.contains("请输入密码") || html.contains("請輸入密碼")) {
                "本章节需要登录 ESJ Zone 账号或输入章节密码。请点击右上角 WebView 图标打开网页登录/解锁后再刷新。"
            } else if (!fullUrl.contains("esjzone")) {
                "本章节指向外部翻译站点 ($fullUrl)，暂无法自动提取正文，请点击右上角 WebView 图标直接查看原网页。"
            } else {
                "本章暂无可提取的正文内容，可能触发了 Cloudflare 验证，请通过 WebView 打开后重试。"
            }
            return NovelChapter(pageTitle, listOf(NovelBlock.Paragraph(notice, indent = false)))
        }

        return NovelChapter(title = pageTitle, blocks = blocks)
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("搜索关键词为空时，下方分类与排序生效"),
        CategoryFilter(),
        SortFilter(),
    )

    private class CategoryFilter : Filter.Select<String>(
        "小说分区",
        arrayOf("全部小说", "日轻翻译", "原创小说"),
    ) {
        private val keys = arrayOf("1", "0", "2")
        fun selectedValue(): String = keys.getOrElse(state) { "1" }
    }

    private class SortFilter : Filter.Select<String>(
        "排序方式",
        arrayOf("综合排行", "最近更新", "最新上架", "最多观看", "最多收藏", "最多字数"),
    ) {
        private val keys = arrayOf("1", "2", "3", "4", "5", "6")
        fun selectedValue(): String = keys.getOrElse(state) { "1" }
    }

    override fun setupExtraPreferences(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_MIRROR
            title = "ESJ Zone 域名镜像"
            entries = arrayOf("www.esjzone.cc (默认)", "www.esjzone.one", "www.esjzone.me")
            entryValues = arrayOf("https://www.esjzone.cc", "https://www.esjzone.one", "https://www.esjzone.me")
            setDefaultValue(DEFAULT_MIRROR)
            summary = "%s"
        }.let(screen::addPreference)
    }

    companion object {
        private const val PREF_MIRROR = "esjzone_mirror"
        private const val DEFAULT_MIRROR = "https://www.esjzone.cc"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        private val FORUM_ID_REGEX = Regex("""/forum/\d+/(\d+)\.html""")
    }
}
