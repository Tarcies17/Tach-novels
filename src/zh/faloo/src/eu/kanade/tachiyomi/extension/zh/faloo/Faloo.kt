package eu.kanade.tachiyomi.extension.zh.faloo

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
import java.net.URLEncoder
import java.nio.charset.Charset

class Faloo : BaseNovelHttpSource() {

    override val name = "飞卢小说网"
    override val lang = "zh"
    override val baseUrl = "https://b.faloo.com"
    override val supportsLatest = true

    private val gbk: Charset = runCatching { Charset.forName("GB18030") }.getOrElse { Charset.forName("GBK") }

    override fun headersBuilder(): Headers.Builder = Headers.Builder()
        .add("User-Agent", DESKTOP_UA)
        .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .add("Accept-Language", "zh-CN,zh;q=0.9")
        .add("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/y_0_$page.html", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseBookList(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/y_0_0_0_0_0_2_$page.html", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseBookList(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            val encoded = URLEncoder.encode(trimmed, "GBK")
            return GET("$baseUrl/l/0/$page.html?k=$encoded", headers)
        }

        var category = "0"
        var sort = "popular"
        filters.forEach { f ->
            when (f) {
                is CategoryFilter -> category = f.selectedValue()
                is SortFilter -> sort = f.selectedValue()
                else -> Unit
            }
        }
        val url = if (sort == "latest") {
            "$baseUrl/y_${category}_0_0_0_0_2_$page.html"
        } else {
            "$baseUrl/y_${category}_$page.html"
        }
        return GET(url, headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseBookList(response)

    private fun parseBookList(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val html = decodeGbk(response.body?.bytes())
        val doc = Jsoup.parse(html, finalUrl)

        val cards = doc.select(".TwoBox02_02")
        val mangas = ArrayList<SManga>(cards.size)
        val seen = HashSet<String>()

        for (card in cards) {
            val link = card.selectFirst(".TwoBox02_08 h1 a[href], .TwoBox02_08 a[href], .TwoBox02_03 a[href]")
                ?: continue
            val m = BOOK_URL_REGEX.find(link.attr("href")) ?: continue
            val relUrl = "/${m.groupValues[1]}"
            if (!seen.add(relUrl)) continue

            val title = link.attr("title").trim().ifBlank { link.text().trim() }
            if (title.isEmpty()) continue

            val cover = card.selectFirst(".TwoBox02_03 img, img")
                ?.let { extractImageUrl(it, finalUrl) }
                ?.let { upgradeHttps(it) }
            val author = card.selectFirst(".TwoBox02_09 a")?.text()?.trim()

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    this.author = author
                    thumbnail_url = cover
                }
            )
        }

        val hasNext = doc.selectFirst("a:contains(下一页), .page a:contains(下一页)") != null || mangas.size >= 28
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val html = decodeGbk(response.body?.bytes())
        val doc = Jsoup.parse(html, finalUrl)

        val title = doc.selectFirst("h1#novelName, h1")?.text()?.trim()
            ?: doc.title().substringBefore("_").substringBefore("-").trim()
        val cover = doc.selectFirst(".T-L-T-Img img, img[src*=img.faloo.com/Novel/]")
            ?.let { extractImageUrl(it, finalUrl) }
            ?.let { upgradeHttps(it) }
        val author = doc.selectFirst(".T-L-O-Z-Box1 a, a[href*=/l_0_1.html?t=2]")?.text()?.trim()
        val intro = doc.selectFirst(".T-L-T-C-Box1, .T-L-T-C-Box2")?.text()?.trim().orEmpty()

        val tags = doc.select(".T-R-T-B2-Box2 a, .T-L-O-Z-Box2 a")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val statusRaw = doc.select(".T-L-O-Z-Box2, .T-R-T-Box").text()
        val status = when {
            statusRaw.contains("已完结") || statusRaw.contains("完本") -> SManga.COMPLETED
            statusRaw.contains("连载") -> SManga.ONGOING
            else -> SManga.UNKNOWN
        }

        return SManga.create().apply {
            this.title = title
            this.author = author
            this.thumbnail_url = cover
            this.genre = tags.joinToString(", ")
            this.description = intro
            this.status = status
        }
    }

    override fun chapterListRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val html = decodeGbk(response.body?.bytes())
        val doc = Jsoup.parse(html, finalUrl)

        val bookTitle = doc.selectFirst("h1#novelName, h1")?.text()?.trim().orEmpty()
        val mulu = doc.getElementById("mulu") ?: doc.body()

        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()
        var inVipSection = false

        for (child in mulu.children()) {
            if (child.hasClass("C-Fo-Z-ML-TitleBox")) {
                inVipSection = child.selectFirst(".VipBtn") != null ||
                    child.text().contains("VIP", ignoreCase = true)
                continue
            }

            val links = child.select(".DivTd3 a[href], .DivTd a[href]")
            if (links.isEmpty()) continue

            for (a in links) {
                val href = a.attr("href").trim()
                val m = CHAPTER_URL_REGEX.find(href) ?: continue
                val relUrl = "/${m.groupValues[1]}"
                if (!seen.add(relUrl)) continue

                val rawAttrTitle = a.attr("title")
                    .replace('\r', ' ')
                    .replace('\n', ' ')
                    .trim()
                val cleanedTitle = cleanChapterTitle(rawAttrTitle, bookTitle)
                    .ifBlank { a.text().trim() }
                if (cleanedTitle.isEmpty()) continue

                val isVip = inVipSection || href.contains("vip.faloo.com", ignoreCase = true)
                val finalName = if (isVip) "$cleanedTitle [VIP]" else cleanedTitle

                chapters.add(
                    SChapter.create().apply {
                        url = relUrl
                        name = finalName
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
                if (!resp.isSuccessful) null else decodeGbk(resp.body?.bytes())
            }
        } catch (_: Throwable) {
            null
        } ?: return NovelChapter(
            chapter.name,
            listOf(NovelBlock.Paragraph("飞卢小说网章节加载失败，请检查网络连接后重试。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.selectFirst(".c_l_title h1, h1")?.text()?.trim()
            ?.ifBlank { chapter.name } ?: chapter.name

        val contentEl = doc.selectFirst(".noveContent")
        val blocks = if (contentEl != null) {
            contentEl.select("script, style, ins, .ad, .ads").remove()
            parseHtmlContainerToBlocks(contentEl, fullUrl, referer = fullUrl)
        } else {
            emptyList()
        }

        if (blocks.isEmpty()) {
            val isVip = chapter.name.contains("[VIP]") ||
                html.contains("您尚未订阅") ||
                html.contains("VIP章节") ||
                html.contains("vip.faloo.com")
            val msg = if (isVip) {
                "本章节为飞卢小说网 VIP 付费章节（飞卢 VIP 正文采用加密图片保护）。如您已订阅，请点击右上角 WebView 图标登录账号阅读。"
            } else {
                "未能提取到本章正文内容，请点击右上角 WebView 图标检查原网页状态。"
            }
            return NovelChapter(pageTitle, listOf(NovelBlock.Paragraph(msg, indent = false)))
        }

        return NovelChapter(title = pageTitle, blocks = blocks)
    }

    override fun isNoiseLine(line: String): Boolean {
        return line.contains("飞卢小说网") ||
            line.contains("b.faloo.com") ||
            line.contains("读书三件事") ||
            line.contains("看书三件事") ||
            line.contains("飞卢提醒您") ||
            line.startsWith("本小说及人物纯属虚构")
    }

    private fun cleanChapterTitle(rawTitle: String, bookTitle: String): String {
        if (rawTitle.isBlank()) return ""
        var s = rawTitle
        if (bookTitle.isNotEmpty() && s.startsWith(bookTitle)) {
            s = s.removePrefix(bookTitle)
        }
        return s.trimStart(':', '：', ' ', '\t', '　', '-', '·').trim()
    }

    private fun upgradeHttps(url: String): String =
        when {
            url.startsWith("//") -> "https:$url"
            url.startsWith("http://") -> url.replaceFirst("http://", "https://")
            else -> url
        }

    private fun decodeGbk(bytes: ByteArray?): String =
        if (bytes == null || bytes.isEmpty()) "" else String(bytes, gbk)

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("关键词为空时下方分类与排序生效"),
        CategoryFilter(),
        SortFilter(),
    )

    private class CategoryFilter : Filter.Select<String>(
        "小说分类",
        arrayOf(
            "全部小说", "同人小说", "二次元 / 轻小说", "玄幻奇幻",
            "都市言情", "科幻网游", "军事历史", "恐怖灵异",
        ),
    ) {
        private val keys = arrayOf("0", "4", "44", "1", "2", "6", "3", "7")
        fun selectedValue(): String = keys.getOrElse(state) { "0" }
    }

    private class SortFilter : Filter.Select<String>(
        "排序方式",
        arrayOf("按人气排行", "按最新更新"),
    ) {
        private val keys = arrayOf("popular", "latest")
        fun selectedValue(): String = keys.getOrElse(state) { "popular" }
    }

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private val BOOK_URL_REGEX = Regex("""/(\d+\.html)(?:\?.*)?$""")
        private val CHAPTER_URL_REGEX = Regex("""/(\d+_\d+\.html)(?:\?.*)?$""")
    }
}
