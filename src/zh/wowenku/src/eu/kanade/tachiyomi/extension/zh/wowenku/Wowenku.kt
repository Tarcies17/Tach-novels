package eu.kanade.tachiyomi.extension.zh.wowenku

import eu.kanade.tachiyomi.lib.novelrenderer.NovelBlock
import eu.kanade.tachiyomi.lib.novelrenderer.NovelChapter
import eu.kanade.tachiyomi.lib.novelsource.BaseNovelHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.nio.charset.Charset

class Wowenku : BaseNovelHttpSource() {

    override val name = "神凑轻小说文库"
    override val lang = "zh"
    override val baseUrl = "https://www.wowenku.com"
    override val supportsLatest = true

    private val gbk: Charset
        get() = try {
            Charset.forName("GB18030")
        } catch (_: Throwable) {
            Charset.forName("GBK")
        }

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .set("Accept-Language", "zh-CN,zh;q=0.9")
        .set("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/modules/article/toplist.php?sort=allvisit&page=$page", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseListResponse(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/modules/article/toplist.php?sort=lastupdate&page=$page", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseListResponse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var searchType = "articlename"
        var rank = "allvisit"

        filters.forEach { f ->
            when (f) {
                is SearchTypeFilter -> searchType = f.selectedValue()
                is RankFilter -> rank = f.selectedValue()
                else -> Unit
            }
        }

        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            return if (page <= 1) {
                val formBody = FormBody.Builder(gbk)
                    .add("searchtype", searchType)
                    .add("searchkey", trimmed)
                    .add("Submit", " 搜 索 ")
                    .build()
                Request.Builder()
                    .url("$baseUrl/modules/article/search.php")
                    .headers(headers)
                    .post(formBody)
                    .build()
            } else {
                val encoded = URLEncoder.encode(trimmed, "GBK")
                GET("$baseUrl/modules/article/search.php?searchtype=$searchType&searchkey=$encoded&page=$page", headers)
            }
        }

        val url = when (rank) {
            "wanjie" -> "$baseUrl/modules/article/articlelist.php?fullflag=1&page=$page"
            "xinfan" -> "$baseUrl/xinfan/"
            "all" -> "$baseUrl/modules/article/articlelist.php?page=$page"
            else -> "$baseUrl/modules/article/toplist.php?sort=$rank&page=$page"
        }
        return GET(url, headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseListResponse(response)

    private fun parseListResponse(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val html = decodeGbk(response.body?.bytes())
        throwIfCloudflareBlocked(response.code, html)
        val doc = Jsoup.parse(html, finalUrl)

        // Single exact search hit redirects directly to /books/read_{id}.html
        val directId = BOOK_ID_REGEX.find(finalUrl)?.groupValues?.get(1)
        if (directId != null && doc.select("#content div[style*=width:382px]").isEmpty()) {
            val detail = parseDetailDoc(doc, finalUrl).apply {
                url = "/books/read_$directId.html"
            }
            return MangasPage(listOf(detail), false)
        }

        val content = doc.getElementById("content") ?: doc.body()
        val cards = content.select("div[style*=width:382px], table.grid td > div[style*=float:left]")
        val mangas = ArrayList<SManga>(cards.size)
        val seen = HashSet<String>()

        for (card in cards) {
            val link = card.selectFirst("b a[href*=/books/read_], a[href*=/books/read_]") ?: continue
            val id = BOOK_ID_REGEX.find(link.attr("href"))?.groupValues?.get(1) ?: continue
            val relUrl = "/books/read_$id.html"
            if (!seen.add(relUrl)) continue

            val title = link.text().trim()
            if (title.isEmpty()) continue

            val bucket = (id.toIntOrNull() ?: 0) / 1000
            val cover = card.selectFirst("img[src*=/files/article/image/]")?.let { extractImageUrl(it, finalUrl) }
                ?: "$baseUrl/files/article/image/$bucket/$id/${id}s.jpg"

            val authorLine = card.select("p").firstOrNull { it.text().contains("著作作者") || it.text().contains("作者") }
                ?.text().orEmpty()
            val author = authorLine
                .substringAfter("著作作者：", authorLine.substringAfter("作者：", ""))
                .substringBefore("·")
                .substringBefore("来自")
                .trim()
                .takeIf { it.isNotEmpty() }

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    this.author = author
                    thumbnail_url = cover
                }
            )
        }

        // Fallback for table rows (e.g. search results table)
        if (mangas.isEmpty()) {
            for (tr in content.select("table.grid tr")) {
                val link = tr.selectFirst("a[href*=/books/read_]") ?: continue
                val id = BOOK_ID_REGEX.find(link.attr("href"))?.groupValues?.get(1) ?: continue
                val relUrl = "/books/read_$id.html"
                if (!seen.add(relUrl)) continue
                val title = link.text().trim()
                if (title.isEmpty()) continue
                val bucket = (id.toIntOrNull() ?: 0) / 1000
                val tds = tr.select("td")
                mangas.add(
                    SManga.create().apply {
                        url = relUrl
                        this.title = title
                        author = tds.getOrNull(2)?.text()?.trim()
                        thumbnail_url = "$baseUrl/files/article/image/$bucket/$id/${id}s.jpg"
                    }
                )
            }
        }

        val hasNext = doc.selectFirst("#pagelink a.next, a.next") != null
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val html = decodeGbk(response.body?.bytes())
        throwIfCloudflareBlocked(response.code, html)
        val doc = Jsoup.parse(html, finalUrl)
        return parseDetailDoc(doc, finalUrl)
    }

    private fun parseDetailDoc(doc: Document, pageUrl: String): SManga {
        val id = BOOK_ID_REGEX.find(pageUrl)?.groupValues?.get(1)
        val defaultCover = id?.toIntOrNull()?.let { "$baseUrl/files/article/image/${it / 1000}/$it/${it}s.jpg" }

        val titleParts = doc.title().trim().split("-")
        val title = titleParts.firstOrNull()?.trim()?.ifBlank { doc.title().trim() } ?: doc.title().trim()
        val authorFromTitle = titleParts.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() && !it.contains("神凑") }

        val content = doc.getElementById("content") ?: doc.body()
        val cover = content.selectFirst("img[src*=/files/article/image/]")?.let { extractImageUrl(it, pageUrl) }
            ?: defaultCover

        val fullText = content.text()
        val author = authorFromTitle ?: Regex("""作者[：:]\s*([^\s/·]+)""").find(fullText)?.groupValues?.get(1)
        val bunko = Regex("""来自\s*([^\s/]+)""").find(fullText)?.groupValues?.get(1)
        val status = when {
            fullText.contains("已完结") || fullText.contains("本书已完结") -> SManga.COMPLETED
            fullText.contains("连载中") -> SManga.ONGOING
            else -> SManga.UNKNOWN
        }

        val intro = fullText.substringAfter("内容简介：", fullText.substringAfter("简介：", ""))
            .substringBefore("最新章节")
            .substringBefore("章节目录")
            .trim()

        return SManga.create().apply {
            this.title = title
            this.author = author
            this.thumbnail_url = cover
            this.genre = bunko
            this.status = status
            this.description = intro
        }
    }

    override fun chapterListRequest(manga: SManga): Request {
        val id = BOOK_ID_REGEX.find(manga.url)?.groupValues?.get(1)?.toIntOrNull()
            ?: throw Exception("无法解析神凑轻小说书籍 ID: ${manga.url}")
        val bucket = id / 1000
        return GET("$baseUrl/read/$bucket/$id/index.html", headers)
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val dirPath = "/" + finalUrl.substringAfter("://").substringAfter("/").substringBeforeLast("/") + "/"
        val html = decodeGbk(response.body?.bytes())
        throwIfCloudflareBlocked(response.code, html)
        val doc = Jsoup.parse(html, finalUrl)

        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()

        val volBoxes = doc.select("div.zjbox")
        if (volBoxes.isNotEmpty()) {
            for (box in volBoxes) {
                val volName = box.selectFirst(".ttname h2, h2")?.text()?.trim().orEmpty()
                for (a in box.select(".zjlist4 ol li a[href$=.html], li a[href$=.html]")) {
                    val href = a.attr("href").trim()
                    val fileName = href.substringAfterLast('/')
                    if (!CHAPTER_FILE_REGEX.matches(fileName)) continue
                    val chUrl = if (href.startsWith("/")) href else dirPath + fileName
                    if (!seen.add(chUrl)) continue
                    val chName = a.text().trim()
                    if (chName.isEmpty()) continue
                    chapters.add(
                        SChapter.create().apply {
                            url = chUrl
                            name = if (volName.isNotEmpty()) "$volName · $chName" else chName
                        }
                    )
                }
            }
        } else {
            for (a in doc.select("li a[href$=.html]")) {
                val href = a.attr("href").trim()
                val fileName = href.substringAfterLast('/')
                if (!CHAPTER_FILE_REGEX.matches(fileName)) continue
                val chUrl = if (href.startsWith("/")) href else dirPath + fileName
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
        }

        chapters.forEachIndexed { idx, ch -> ch.chapter_number = (idx + 1).toFloat() }
        chapters.reverse()
        return chapters
    }

    override fun loadNovelChapter(chapter: SChapter): NovelChapter {
        val fullUrl = resolveUrl(baseUrl, chapter.url)
        var lastCode = 0
        var lastHtml = ""
        val html = try {
            val resp = rawClient.newCall(GET(fullUrl, headers)).execute()
            try {
                lastCode = resp.code
                val text = decodeGbk(resp.body?.bytes())
                lastHtml = text
                if (resp.isSuccessful) text else null
            } finally {
                resp.close()
            }
        } catch (_: Throwable) {
            null
        } ?: return NovelChapter(
            chapter.name,
            listOf(
                NovelBlock.Paragraph(
                    if (isCloudflareChallenge(lastCode, lastHtml)) {
                        "神凑轻小说文库触发了 Cloudflare 验证，请点击右上角 WebView 图标打开 $baseUrl 完成一次验证后刷新。"
                    } else {
                        "神凑轻小说文库章节加载失败，请检查网络连接后重试。"
                    },
                    indent = false,
                )
            ),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.title().substringBefore("-神凑").trim().ifBlank { chapter.name }

        val rawBlocks = ArrayList<NovelBlock>()
        val goIdx = html.indexOf("<!--go-->")
        val overIdx = html.indexOf("<!--over-->")
        if (goIdx >= 0) {
            val slice = if (overIdx > goIdx) {
                html.substring(goIdx + 9, overIdx)
            } else {
                html.substring(goIdx + 9)
            }
            val fragment = Jsoup.parseBodyFragment(slice, fullUrl).body()
            rawBlocks.addAll(parseHtmlContainerToBlocks(fragment, fullUrl, referer = fullUrl))
        } else {
            val fallback = doc.getElementById("content") ?: doc.getElementById("BookSee_Mid")
            if (fallback != null) {
                rawBlocks.addAll(parseHtmlContainerToBlocks(fallback, fullUrl, referer = fullUrl))
            }
        }

        val blocks = ArrayList<NovelBlock>(rawBlocks.size)
        for (b in rawBlocks) {
            if (b is NovelBlock.Image) {
                blocks.add(b.copy(url = rewriteLegacyImageUrl(b.url)))
            } else {
                blocks.add(b)
            }
        }

        if (blocks.isEmpty()) {
            blocks.add(NovelBlock.Paragraph("未能提取到本章正文内容，请点击右上角 WebView 图标检查原网页。", indent = false))
        }
        return NovelChapter(title = pageTitle, blocks = blocks)
    }

    private fun rewriteLegacyImageUrl(url: String): String {
        return when {
            url.startsWith("http://www.shencou.com/") -> url.replaceFirst("http://www.shencou.com/", "https://www.wowenku.com/")
            url.startsWith("https://www.shencou.com/") -> url.replaceFirst("https://www.shencou.com/", "https://www.wowenku.com/")
            url.startsWith("http://www.wowenku.com/") -> url.replaceFirst("http://www.wowenku.com/", "https://www.wowenku.com/")
            else -> url
        }
    }

    private fun isCloudflareChallenge(code: Int, html: String): Boolean {
        if (code == 403 || code == 503) {
            if (html.contains("Cloudflare", ignoreCase = true) ||
                html.contains("cf_chl_opt", ignoreCase = true) ||
                html.contains("Just a moment", ignoreCase = true) ||
                html.contains("Attention Required", ignoreCase = true)
            ) return true
        }
        return html.contains("cf_chl_opt", ignoreCase = true) ||
            html.contains("challenges.cloudflare.com", ignoreCase = true)
    }

    private fun throwIfCloudflareBlocked(code: Int, html: String) {
        if (isCloudflareChallenge(code, html)) {
            throw Exception("神凑轻小说文库触发了 Cloudflare 验证：请点击右上角 WebView 打开 $baseUrl 完成验证后刷新")
        }
    }

    override fun isNoiseLine(line: String): Boolean {
        return line.contains("wowenku.com") ||
            line.contains("神凑轻小说") ||
            line.contains("神凑小说网") ||
            line == "上一章" ||
            line == "下一章" ||
            line == "返回目录"
    }

    private fun decodeGbk(bytes: ByteArray?): String =
        if (bytes == null || bytes.isEmpty()) "" else String(bytes, gbk)

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("关键词搜索时可选搜索类型；留空时下方榜单生效"),
        SearchTypeFilter(),
        RankFilter(),
    )

    private class SearchTypeFilter : Filter.Select<String>(
        "搜索方式",
        arrayOf("按书名搜索", "按作者搜索", "按关键字搜索"),
    ) {
        private val keys = arrayOf("articlename", "author", "keywords")
        fun selectedValue(): String = keys.getOrElse(state) { "articlename" }
    }

    private class RankFilter : Filter.Select<String>(
        "排行榜 / 专区",
        arrayOf("总点击榜", "最近更新", "总推荐榜", "月点击榜", "周点击榜", "总收藏榜", "最新入库", "完结轻小说", "新番轻小说", "全部文库"),
    ) {
        private val keys = arrayOf(
            "allvisit", "lastupdate", "allvote", "monthvisit",
            "weekvisit", "goodnum", "postdate", "wanjie", "xinfan", "all",
        )
        fun selectedValue(): String = keys.getOrElse(state) { "allvisit" }
    }

    companion object {
        private val BOOK_ID_REGEX = Regex("""/books/read_(\d+)\.html""")
        private val CHAPTER_FILE_REGEX = Regex("""^\d+\.html$""")
    }
}
