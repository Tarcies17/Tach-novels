package eu.kanade.tachiyomi.extension.zh.piaotia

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

class Piaotia : BaseNovelHttpSource() {

    override val name = "飘天文学"
    override val lang = "zh"
    override val baseUrl = "https://www.piaotia.com"
    override val supportsLatest = true

    private val gbk: Charset = runCatching { Charset.forName("GB18030") }.getOrElse { Charset.forName("GBK") }

    override fun headersBuilder(): Headers.Builder = Headers.Builder()
        .add("User-Agent", DESKTOP_UA)
        .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .add("Accept-Language", "zh-CN,zh;q=0.9")
        .add("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/booktopallvisit/0/$page.html", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseTableList(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/booktoplastupdate/0/$page.html", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseTableList(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            val encoded = URLEncoder.encode(trimmed, "GBK")
            return GET(
                "$baseUrl/modules/article/search.php?searchtype=articlename&searchkey=$encoded&page=$page",
                headers,
            )
        }

        var category = "0"
        var rank = "booktopallvisit"
        filters.forEach { f ->
            when (f) {
                is CategoryFilter -> category = f.selectedValue()
                is RankFilter -> rank = f.selectedValue()
                else -> Unit
            }
        }
        val url = if (category != "0") {
            "$baseUrl/booksort/$category/0/$page.html"
        } else {
            "$baseUrl/$rank/0/$page.html"
        }
        return GET(url, headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseTableList(response)

    private fun parseTableList(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val html = decodeGbk(response.body?.bytes())
        val doc = Jsoup.parse(html, finalUrl)

        // Single exact search hit redirects directly to /bookinfo/{bucket}/{id}.html
        if (BOOKINFO_REGEX.containsMatchIn(finalUrl) && doc.select("table.grid tr").size <= 2) {
            val detail = parseDetailDoc(doc, finalUrl).apply {
                url = "/" + finalUrl.substringAfter("://").substringAfter("/")
            }
            return MangasPage(listOf(detail), false)
        }

        val rows = doc.select("table.grid tr, #content table tr")
        val mangas = ArrayList<SManga>()
        val seen = HashSet<String>()

        for (tr in rows) {
            val link = tr.selectFirst("a[href*=/bookinfo/]") ?: continue
            val m = BOOKINFO_REGEX.find(link.attr("href")) ?: continue
            val bucket = m.groupValues[1]
            val id = m.groupValues[2]
            val relUrl = "/bookinfo/$bucket/$id.html"
            if (!seen.add(relUrl)) continue

            val title = link.text().trim()
            if (title.isEmpty()) continue

            val tds = tr.select("td")
            val author = tds.getOrNull(2)?.text()?.trim()
            val statusStr = tds.getOrNull(5)?.text()?.trim().orEmpty()

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    this.author = author
                    thumbnail_url = "$baseUrl/files/article/image/$bucket/$id/${id}s.jpg"
                    status = when {
                        statusStr.contains("完") -> SManga.COMPLETED
                        statusStr.contains("连") -> SManga.ONGOING
                        else -> SManga.UNKNOWN
                    }
                }
            )
        }

        val hasNext = doc.selectFirst("a.next, #pagelink a.next") != null || mangas.size >= 25
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val html = decodeGbk(response.body?.bytes())
        val doc = Jsoup.parse(html, finalUrl)
        return parseDetailDoc(doc, finalUrl)
    }

    private fun parseDetailDoc(doc: org.jsoup.nodes.Document, pageUrl: String): SManga {
        val m = BOOKINFO_REGEX.find(pageUrl)
        val defaultCover = if (m != null) {
            "$baseUrl/files/article/image/${m.groupValues[1]}/${m.groupValues[2]}/${m.groupValues[2]}s.jpg"
        } else null

        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.title().substringBefore("最新章节").substringBefore("全本").trim()

        val tdText = doc.select("#content table td").map { it.text().trim() }
        val author = tdText.firstOrNull { it.startsWith("作") && it.contains("：") }
            ?.substringAfter("：")?.trim()
        val category = tdText.firstOrNull { it.startsWith("类") && it.contains("：") }
            ?.substringAfter("：")?.trim()
        val statusRaw = tdText.firstOrNull { it.contains("文章状态") || it.contains("连载状态") }
            ?.substringAfter("：")?.trim().orEmpty()
        val status = when {
            statusRaw.contains("完") -> SManga.COMPLETED
            statusRaw.contains("连") -> SManga.ONGOING
            else -> SManga.UNKNOWN
        }

        val cover = doc.selectFirst("img[src*=/files/article/image/]")?.attr("src")
            ?.let { resolveUrl(pageUrl, it) } ?: defaultCover

        val introRaw = doc.select("#content td").firstOrNull { it.text().contains("内容简介") }
            ?.text()?.substringAfter("内容简介：")?.substringAfter("内容简介:")?.trim().orEmpty()

        return SManga.create().apply {
            this.title = title
            this.author = author
            this.thumbnail_url = cover
            this.status = status
            this.genre = category
            this.description = introRaw
        }
    }

    override fun chapterListRequest(manga: SManga): Request {
        val m = BOOKINFO_REGEX.find(manga.url)
            ?: throw Exception("无法解析飘天文学书籍链接: ${manga.url}")
        return GET("$baseUrl/html/${m.groupValues[1]}/${m.groupValues[2]}/index.html", headers)
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val dirPath = "/" + finalUrl.substringAfter("://").substringAfter("/").substringBeforeLast("/") + "/"
        val html = decodeGbk(response.body?.bytes())
        val doc = Jsoup.parse(html, finalUrl)

        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()
        for (a in doc.select(".centent li a[href$=.html], .mainbody li a[href$=.html], li a[href$=.html]")) {
            val href = a.attr("href").trim()
            if (!CHAPTER_FILE_REGEX.matches(href)) continue
            val chUrl = dirPath + href
            if (!seen.add(chUrl)) continue
            val chName = a.text().trim()
            if (chName.isEmpty()) continue
            chapters.add(
                SChapter.create().apply {
                    url = chUrl
                    name = chName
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
            rawClient.newCall(GET(fullUrl, headers)).execute().use { resp ->
                if (!resp.isSuccessful) null else decodeGbk(resp.body?.bytes())
            }
        } catch (_: Throwable) {
            null
        } ?: return NovelChapter(
            chapter.name,
            listOf(NovelBlock.Paragraph("飘天文学章节加载失败，请检查网络后重试。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.selectFirst("h1")?.text()?.trim()
            ?.substringAfterLast(" ")?.ifBlank { chapter.name } ?: chapter.name

        // Piaotia places the chapter text directly inside <body> between the top ad tables and .bottomlink
        val blocks = ArrayList<NovelBlock>()
        val bodyHtml = html
            .substringAfter("</table>", html)
            .substringBefore("<div class=\"bottomlink\"", "")
            .ifBlank { html }

        val cleanedHtml = bodyHtml
            .replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<table[\\s\\S]*?</table>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<div[^>]*class=\"(?:toplink|bottomlink|hottext)\"[\\s\\S]*?</div>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<h1[\\s\\S]*?</h1>", RegexOption.IGNORE_CASE), "")

        val fragment = Jsoup.parseBodyFragment(cleanedHtml, fullUrl).body()
        blocks.addAll(parseHtmlContainerToBlocks(fragment, fullUrl, referer = fullUrl))

        if (blocks.isEmpty()) {
            blocks.add(NovelBlock.Paragraph("未能提取到本章正文内容，请点击 WebView 检查原网页。", indent = false))
        }
        return NovelChapter(title = pageTitle, blocks = blocks)
    }

    override fun isNoiseLine(line: String): Boolean {
        return line.contains("飘天文学") ||
            line.contains("piaotia.com") ||
            line.contains("piaotian.") ||
            line.startsWith("（未完待续") ||
            line.startsWith("(未完待续") ||
            line == "返回书页" ||
            line == "上一章" ||
            line == "下一章" ||
            line == "加入书签" ||
            line == "投推荐票" ||
            line == "返回目录"
    }

    private fun decodeGbk(bytes: ByteArray?): String =
        if (bytes == null || bytes.isEmpty()) "" else String(bytes, gbk)

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("关键词为空时下方分类与榜单生效"),
        CategoryFilter(),
        RankFilter(),
    )

    private class CategoryFilter : Filter.Select<String>(
        "小说分类",
        arrayOf("全部 (使用下方榜单)", "玄幻魔法", "武侠修真", "都市言情", "历史军事", "网游竞技", "科幻小说", "恐怖灵异", "同人漫画", "其他类型", "全本完结"),
    ) {
        private val keys = arrayOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10")
        fun selectedValue(): String = keys.getOrElse(state) { "0" }
    }

    private class RankFilter : Filter.Select<String>(
        "全站榜单",
        arrayOf("总点击榜", "总推荐榜", "月点击榜", "周点击榜", "最新入库", "最近更新"),
    ) {
        private val keys = arrayOf(
            "booktopallvisit",
            "booktopallvote",
            "booktopmonthvisit",
            "booktopweekvisit",
            "booktoppostdate",
            "booktoplastupdate",
        )
        fun selectedValue(): String = keys.getOrElse(state) { "booktopallvisit" }
    }

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private val BOOKINFO_REGEX = Regex("""/bookinfo/(\d+)/(\d+)\.html""")
        private val CHAPTER_FILE_REGEX = Regex("""^\d+\.html$""")
    }
}
