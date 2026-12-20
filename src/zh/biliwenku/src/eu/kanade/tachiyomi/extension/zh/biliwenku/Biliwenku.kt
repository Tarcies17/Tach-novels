package eu.kanade.tachiyomi.extension.zh.biliwenku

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

class Biliwenku : BaseNovelHttpSource() {

    override val name = "哔哩轻小说文库"
    override val lang = "zh"
    override val baseUrl = "https://www.biliwenku.com"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .set("Accept-Language", "zh-CN,zh;q=0.9")
        .set("Referer", "$baseUrl/")

    private fun pad2(page: Int): String = if (page < 10) "0$page" else page.toString()

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/rank/click_all_${pad2(page)}.html", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseCardList(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/rank/recent_update_${pad2(page)}.html", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseCardList(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            val url = if (page <= 1) {
                "$baseUrl/search.html?keyword=${urlEncode(trimmed)}"
            } else {
                "$baseUrl/search.html?keyword=${urlEncode(trimmed)}&page=$page"
            }
            return GET(url, headers)
        }

        var bunko = ""
        var rank = "click_all"
        filters.forEach { f ->
            when (f) {
                is BunkoFilter -> bunko = f.selectedValue()
                is RankFilter -> rank = f.selectedValue()
                else -> Unit
            }
        }

        val url = when {
            bunko.isNotEmpty() -> {
                if (page <= 1) "$baseUrl/shuku/$bunko.html"
                else "$baseUrl/shuku/${bunko}_${pad2(page)}.html"
            }
            rank == "topfull" -> "$baseUrl/topfull_$page.html"
            else -> "$baseUrl/rank/${rank}_${pad2(page)}.html"
        }
        return GET(url, headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseCardList(response)

    private fun parseCardList(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val html = response.body?.string().orEmpty()
        val doc = Jsoup.parse(html, finalUrl)

        val cards = doc.select(".rank-modules-works-item")
        val mangas = ArrayList<SManga>(cards.size)
        val seen = HashSet<String>()

        for (card in cards) {
            val link = card.selectFirst("a.rank-modules-works-item-title[href*=/novel/], a[href*=/novel/]")
                ?: continue
            val m = NOVEL_ID_REGEX.find(link.attr("href")) ?: continue
            val relUrl = "/novel/${m.groupValues[1]}/"
            if (!seen.add(relUrl)) continue

            val title = card.selectFirst(".rank-modules-works-item-title")?.let {
                it.attr("title").trim().ifBlank { it.text().trim() }
            } ?: card.selectFirst("img")?.attr("alt")?.trim().orEmpty()
            if (title.isEmpty()) continue

            val cover = card.selectFirst("img")?.let { extractImageUrl(it, finalUrl) }
                ?.takeIf { !it.contains("cover-placeholder") }
            val author = card.selectFirst(".rank-modules-works-item-author, .author, a[href*=/author/]")
                ?.text()?.trim()

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    this.author = author
                    thumbnail_url = cover
                }
            )
        }

        val hasNext = doc.selectFirst("a:contains(下一页), a.next") != null
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val ogTitle = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?.substringBefore(" 小说免费阅读")?.trim().orEmpty()
        val title = doc.selectFirst("h1")?.text()?.trim()?.ifBlank { ogTitle } ?: ogTitle

        val pageTitle = doc.title()
        val authorFromTitle = pageTitle
            .substringAfter("无弹窗-", "")
            .substringBefore(" - 哔哩")
            .trim()
            .takeIf { it.isNotEmpty() && !it.contains("哔哩") }
        val author = doc.selectFirst(".book-author a, .author-name, a[href*=/author/]")?.text()?.trim()
            ?.ifBlank { authorFromTitle } ?: authorFromTitle

        val ogImg = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()
            ?.takeIf { it.isNotEmpty() && !it.contains("cover-placeholder") }
            ?.let { resolveUrl(finalUrl, it) }
        val cover = ogImg ?: doc.selectFirst("img[src*=/images/covers/]")?.let { extractImageUrl(it, finalUrl) }

        val desc = doc.selectFirst(".book-intro, .intro-content, .book-description")?.text()?.trim()
            ?.ifBlank { doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim().orEmpty() }
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim().orEmpty()

        val tags = doc.select("a[href*=/shuku/cat_], a[href*=/shuku/tag_], a[href*=/tags/]")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() && it != "最近更新" }
            .distinct()

        val metaText = doc.select(".book-meta, .book-info, .status").text()
        val status = when {
            metaText.contains("完结") -> SManga.COMPLETED
            metaText.contains("连载") -> SManga.ONGOING
            else -> SManga.UNKNOWN
        }

        return SManga.create().apply {
            this.title = title
            this.author = author
            this.thumbnail_url = cover
            this.genre = tags.joinToString(", ")
            this.description = desc
            this.status = status
        }
    }

    override fun chapterListRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()
        var currentVol = ""

        val listItems = doc.select("div.chapter-list-container ol li")
        for (li in listItems) {
            if (li.hasClass("volume-title-li")) {
                currentVol = li.text().trim()
                    .removePrefix("分卷：")
                    .removePrefix("分卷:")
                    .trim()
                continue
            }
            val a = li.selectFirst("a[href*=/novel/]") ?: continue
            val href = a.attr("href").trim()
            val m = CHAPTER_URL_REGEX.find(href) ?: continue
            val relUrl = m.value
            if (!seen.add(relUrl)) continue

            val chTitle = a.selectFirst(".chapter-title")?.text()?.trim()
                ?.ifBlank { a.attr("title").trim() }
                ?.ifBlank { a.text().trim() }
                ?: a.text().trim()
            if (chTitle.isEmpty()) continue

            val fullName = if (currentVol.isNotEmpty()) "$currentVol · $chTitle" else chTitle
            chapters.add(
                SChapter.create().apply {
                    url = relUrl
                    name = fullName
                }
            )
        }

        chapters.forEachIndexed { idx, ch -> ch.chapter_number = (idx + 1).toFloat() }
        chapters.reverse()
        return chapters
    }

    override fun loadNovelChapter(chapter: SChapter): NovelChapter {
        val fullUrl = resolveUrl(baseUrl, chapter.url)
        val html = try {
            val resp = rawClient.newCall(GET(fullUrl, headers)).execute()
            try {
                if (resp.isSuccessful) resp.body?.string() else null
            } finally {
                resp.close()
            }
        } catch (_: Throwable) {
            null
        } ?: return NovelChapter(
            chapter.name,
            listOf(NovelBlock.Paragraph("哔哩轻小说文库章节加载失败，请检查网络连接后重试。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.selectFirst(".chapter-breadcrumb .breadcrumb-current, h1")?.text()?.trim()
            ?.ifBlank { chapter.name } ?: chapter.name

        val contentEl = doc.getElementById("TextContent") ?: doc.selectFirst(".TextContent")
        val blocks = if (contentEl != null) {
            contentEl.select(".image-skeleton, .image-error, script, style, ins").remove()
            parseHtmlContainerToBlocks(contentEl, fullUrl, referer = fullUrl)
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

    override fun isNoiseLine(line: String): Boolean {
        return line.contains("biliwenku.com") ||
            line.contains("哔哩轻小说文库") ||
            line == "图片加载失败"
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("关键词留空时下方文库或榜单生效"),
        BunkoFilter(),
        RankFilter(),
    )

    private class BunkoFilter : Filter.Select<String>(
        "按文库筛选",
        arrayOf(
            "全部 (使用下方榜单)", "电击文库", "富士见文库", "角川文库", "MFJ文库",
            "Fami通文库", "GA文库", "HJ文库", "一迅社", "集英社文库",
            "小学馆", "讲谈社", "少女文库", "其他文库", "SF文库",
        ),
    ) {
        private val keys = arrayOf(
            "", "cat_01", "cat_02", "cat_03", "cat_04",
            "cat_05", "cat_06", "cat_07", "cat_08", "cat_09",
            "cat_10", "cat_11", "cat_12", "cat_13", "cat_14",
        )
        fun selectedValue(): String = keys.getOrElse(state) { "" }
    }

    private class RankFilter : Filter.Select<String>(
        "排行榜 / 完结",
        arrayOf("总点击榜", "周点击榜", "月点击榜", "总推荐榜", "月推荐榜", "总收藏榜", "最新入库", "最近更新", "全本完结"),
    ) {
        private val keys = arrayOf(
            "click_all", "click_week", "click_month", "vote_all",
            "vote_month", "favorites", "newest", "recent_update", "topfull",
        )
        fun selectedValue(): String = keys.getOrElse(state) { "click_all" }
    }

    companion object {
        private val NOVEL_ID_REGEX = Regex("""/novel/(\d+)/?""")
        private val CHAPTER_URL_REGEX = Regex("""/novel/\d+/\d+\.html""")
    }
}
