package eu.kanade.tachiyomi.extension.zh.sfacg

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

class Sfacg : BaseNovelHttpSource() {

    override val name = "SF轻小说"
    override val lang = "zh"
    override val baseUrl = "https://book.sfacg.com"
    override val supportsLatest = true

    override fun headersBuilder(): Headers.Builder = Headers.Builder()
        .add("User-Agent", DESKTOP_UA)
        .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .add("Accept-Language", "zh-CN,zh;q=0.9")
        .add("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/List/default.aspx?tid=-1&if=2&ud=1&PageIndex=$page", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseListPage(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/List/default.aspx?tid=-1&if=2&ud=0&PageIndex=$page", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseListPage(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            return GET("http://s.sfacg.com/?Key=${urlEncode(trimmed)}&S=1&SS=0&PageIndex=$page", headers)
        }

        var tid = "-1"
        var sort = "1"
        var status = "2"
        filters.forEach { f ->
            when (f) {
                is CategoryFilter -> tid = f.selectedValue()
                is SortFilter -> sort = f.selectedValue()
                is StatusFilter -> status = f.selectedValue()
                else -> Unit
            }
        }
        return GET("$baseUrl/List/default.aspx?tid=$tid&if=$status&ud=$sort&PageIndex=$page", headers)
    }

    override fun searchMangaParse(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val html = response.body?.string().orEmpty()
        val doc = Jsoup.parse(html, finalUrl)

        // s.sfacg.com uses <ul style="width:100%"> instead of ul.Comic_Pic_List
        if (finalUrl.contains("s.sfacg.com")) {
            val uls = doc.select("ul:has(li.Conjunction)")
            val mangas = ArrayList<SManga>(uls.size)
            val seen = HashSet<String>()
            for (ul in uls) {
                val link = ul.selectFirst("a[href*=/Novel/]") ?: continue
                val nid = NOVEL_ID_REGEX.find(link.attr("href"))?.groupValues?.get(1) ?: continue
                val relUrl = "/Novel/$nid/"
                if (!seen.add(relUrl)) continue
                val title = link.text().trim()
                if (title.isEmpty()) continue
                val imgSrc = ul.selectFirst("img")?.attr("src")?.trim().orEmpty()
                val cover = normalizeCover(imgSrc)
                val infoText = ul.select("li").getOrNull(1)?.text().orEmpty()
                val author = infoText.substringAfter("综合信息：", "").substringBefore("/").trim()
                    .takeIf { it.isNotEmpty() }
                mangas.add(
                    SManga.create().apply {
                        url = relUrl
                        this.title = title
                        thumbnail_url = cover
                        this.author = author
                    }
                )
            }
            val hasNext = doc.selectFirst("a:contains(下一页), .pagebar a.next") != null
            return MangasPage(mangas, hasNext)
        }

        return parseListDoc(doc, finalUrl)
    }

    private fun parseListPage(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)
        return parseListDoc(doc, finalUrl)
    }

    private fun parseListDoc(doc: org.jsoup.nodes.Document, pageUrl: String): MangasPage {
        val cards = doc.select("ul.Comic_Pic_List")
        val mangas = ArrayList<SManga>(cards.size)
        val seen = HashSet<String>()

        for (ul in cards) {
            val link = ul.selectFirst("strong a[href*=/Novel/], a[href*=/Novel/]") ?: continue
            val nid = NOVEL_ID_REGEX.find(link.attr("href"))?.groupValues?.get(1) ?: continue
            val relUrl = "/Novel/$nid/"
            if (!seen.add(relUrl)) continue

            val title = ul.selectFirst("strong a")?.text()?.trim()
                ?: ul.selectFirst("img")?.attr("alt")?.trim()
                ?: link.text().trim()
            if (title.isEmpty()) continue

            val cover = ul.selectFirst("img")?.attr("src")?.let { normalizeCover(it) }
            val author = ul.selectFirst("a[href*=/Club/]")?.text()?.trim()

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    thumbnail_url = cover
                    this.author = author
                }
            )
        }

        val hasNext = doc.selectFirst("a:contains(下一页), .pagebar a:contains(下一页)") != null || mangas.size >= 18
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val title = doc.selectFirst("h1.title .text, h1 .text, h1")?.text()?.trim().orEmpty()
        val author = doc.selectFirst(".author-name span, .author-name a, .author-info .author-name")?.text()?.trim()
        val cover = doc.selectFirst(".summary-pic img, img[src*=NovelCover]")?.attr("src")
            ?.let { normalizeCover(it) }

        val statusRaw = doc.select(".text-row span, .count-detail").text()
        val status = when {
            statusRaw.contains("已完结") || statusRaw.contains("完结") -> SManga.COMPLETED
            statusRaw.contains("连载中") || statusRaw.contains("连载") -> SManga.ONGOING
            else -> SManga.UNKNOWN
        }

        val tags = doc.select("li.tag a .text, .tag-list a .text, .tag-list a")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val intro = doc.selectFirst("p.introduce, .introduce")?.text()?.trim().orEmpty()

        return SManga.create().apply {
            this.title = title
            this.author = author
            this.thumbnail_url = cover
            this.status = status
            this.genre = tags.joinToString(", ")
            this.description = intro
        }
    }

    override fun chapterListRequest(manga: SManga): Request {
        val nid = NOVEL_ID_REGEX.find(manga.url)?.groupValues?.get(1) ?: manga.url.trim('/')
        return GET("$baseUrl/Novel/$nid/MainIndex/", headers)
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()
        val volumes = doc.select(".story-catalog")

        if (volumes.isNotEmpty()) {
            for (vol in volumes) {
                val volTitle = vol.selectFirst("h3.catalog-title, .catalog-title")?.text()?.trim().orEmpty()
                for (a in vol.select(".catalog-list a[href*=/Novel/]")) {
                    val href = a.attr("href").trim()
                    if (href.isEmpty() || !seen.add(href)) continue
                    val rawTitle = a.attr("title").trim().ifBlank { a.text().trim() }
                    if (rawTitle.isEmpty()) continue
                    val isVip = a.selectFirst(".icn-lock, .vip-icon, .icon-lock") != null ||
                        a.hasClass("vip") || a.text().contains("VIP")
                    val vipTag = if (isVip) " [VIP]" else ""
                    val fullName = if (volTitle.isNotEmpty()) "$volTitle · $rawTitle$vipTag" else "$rawTitle$vipTag"
                    chapters.add(
                        SChapter.create().apply {
                            url = href
                            name = fullName
                        }
                    )
                }
            }
        } else {
            for (a in doc.select("a[href*=/Novel/]")) {
                val href = a.attr("href").trim()
                if (!CHAPTER_URL_REGEX.containsMatchIn(href) || !seen.add(href)) continue
                val rawTitle = a.attr("title").trim().ifBlank { a.text().trim() }
                if (rawTitle.isEmpty()) continue
                chapters.add(
                    SChapter.create().apply {
                        url = href
                        name = rawTitle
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
        val html = try {
            rawClient.newCall(GET(fullUrl, headers)).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        } catch (_: Throwable) {
            null
        } ?: return NovelChapter(
            chapter.name,
            listOf(NovelBlock.Paragraph("SF轻小说章节加载失败，请检查网络连接后重试。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.selectFirst("h1.article-title, .article-hd h1, h1")?.text()?.trim()
            ?.ifBlank { chapter.name } ?: chapter.name

        val bodyEl = doc.getElementById("ChapterBody")
        val blocks = if (bodyEl != null) {
            parseHtmlContainerToBlocks(bodyEl, fullUrl, referer = fullUrl)
        } else {
            emptyList()
        }

        if (blocks.isEmpty()) {
            val isVip = html.contains("VIP章节") || html.contains("订阅") || html.contains("vip-chapter")
            val msg = if (isVip) {
                "本章节为 SF轻小说 VIP 付费章节。如您已购买，请点击右上角 WebView 图标登录 SF轻小说账号后再刷新阅读。"
            } else {
                "本章正文加载失败，请点击右上角 WebView 图标查看网页状态。"
            }
            return NovelChapter(pageTitle, listOf(NovelBlock.Paragraph(msg, indent = false)))
        }

        return NovelChapter(title = pageTitle, blocks = blocks)
    }

    private fun normalizeCover(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        return when {
            s.startsWith("//") -> "https:$s"
            s.startsWith("http://") -> s.replaceFirst("http://", "https://")
            s.startsWith("http") -> s
            else -> resolveUrl(baseUrl, s)
        }
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("关键词为空时下方分类与排序生效"),
        CategoryFilter(),
        SortFilter(),
        StatusFilter(),
    )

    private class CategoryFilter : Filter.Select<String>(
        "题材分类",
        arrayOf("全部", "魔幻", "玄幻", "古风", "科幻", "校园", "都市", "游戏", "同人", "悬疑"),
    ) {
        private val keys = arrayOf("-1", "21", "22", "23", "24", "25", "26", "27", "28", "29")
        fun selectedValue(): String = keys.getOrElse(state) { "-1" }
    }

    private class SortFilter : Filter.Select<String>(
        "排序方式",
        arrayOf("按人气排行", "按最新更新", "按最新上架"),
    ) {
        private val keys = arrayOf("1", "0", "2")
        fun selectedValue(): String = keys.getOrElse(state) { "1" }
    }

    private class StatusFilter : Filter.Select<String>(
        "连载状态",
        arrayOf("全部", "仅看已完结", "仅看连载中"),
    ) {
        private val keys = arrayOf("2", "1", "0")
        fun selectedValue(): String = keys.getOrElse(state) { "2" }
    }

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private val NOVEL_ID_REGEX = Regex("""/Novel/(\d+)""")
        private val CHAPTER_URL_REGEX = Regex("""/Novel/\d+/\d+/\d+/""")
    }
}
