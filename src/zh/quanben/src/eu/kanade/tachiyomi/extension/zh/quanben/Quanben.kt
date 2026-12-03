package eu.kanade.tachiyomi.extension.zh.quanben

import eu.kanade.tachiyomi.lib.novelrenderer.NovelBlock
import eu.kanade.tachiyomi.lib.novelrenderer.NovelChapter
import eu.kanade.tachiyomi.lib.novelsource.BaseNovelHttpSource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import kotlin.random.Random

class Quanben : BaseNovelHttpSource() {

    override val name = "全本小说网"
    override val lang = "zh"
    override val baseUrl = "https://www.quanben.io"
    override val supportsLatest = true

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override fun headersBuilder(): Headers.Builder = Headers.Builder()
        .add("User-Agent", DESKTOP_UA)
        .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .add("Accept-Language", "zh-CN,zh;q=0.9")
        .add("Referer", "$baseUrl/")

    private fun categoryUrl(cat: String, page: Int): String =
        if (page <= 1) "$baseUrl/c/$cat.html" else "$baseUrl/c/${cat}_$page.html"

    override fun popularMangaRequest(page: Int): Request =
        GET(categoryUrl("xuanhuan", page), headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseBookList(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET(categoryUrl("dushi", page), headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseBookList(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            return GET("$baseUrl/index.php?c=book&a=search&keywords=${urlEncode(trimmed)}", headers)
        }

        var category = "xuanhuan"
        filters.forEach { f ->
            if (f is CategoryFilter) {
                category = f.selectedValue()
            }
        }
        return GET(categoryUrl(category, page), headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseBookList(response)

    private fun parseBookList(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val html = response.body?.string().orEmpty()
        val doc = Jsoup.parse(html, finalUrl)

        val cards = doc.select("div.list2")
        val mangas = ArrayList<SManga>(cards.size)
        val seen = HashSet<String>()

        for (card in cards) {
            val link = card.selectFirst("h3 a[href*=/n/], a[href*=/n/]") ?: continue
            val relUrl = normalizeBookPath(link.attr("href")) ?: continue
            if (!seen.add(relUrl)) continue

            val title = card.selectFirst("span[itemprop=name]")?.text()?.trim()
                ?.ifBlank { link.text().trim() } ?: link.text().trim()
            if (title.isEmpty()) continue

            val author = card.selectFirst("span[itemprop=author]")?.text()?.trim()
            val desc = card.selectFirst("p[itemprop=description]")?.text()?.trim()
            val cover = card.selectFirst("img[itemprop=image], img")?.let { extractImageUrl(it, finalUrl) }

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    this.author = author
                    this.description = desc
                    thumbnail_url = cover
                    status = SManga.COMPLETED
                }
            )
        }

        val isSearch = finalUrl.contains("a=search")
        val hasNext = !isSearch && doc.selectFirst("a:contains(下一页), a.next") != null
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val title = doc.selectFirst("h1 span[itemprop=name], span[itemprop=name], h1")?.text()?.trim()
            ?: doc.title().substringBefore("_").substringBefore("-").trim()
        val author = doc.selectFirst("span[itemprop=author]")?.text()?.trim()
        val category = doc.selectFirst("span[itemprop=category]")?.text()?.trim()
        val cover = doc.selectFirst("img[itemprop=image], .list2 img")?.let { extractImageUrl(it, finalUrl) }
        val desc = doc.selectFirst("div.description, p[itemprop=description], [itemprop=description]")
            ?.text()?.trim().orEmpty()

        val pageText = doc.select(".list2, .box").text()
        val status = when {
            pageText.contains("连载") -> SManga.ONGOING
            else -> SManga.COMPLETED
        }

        return SManga.create().apply {
            this.title = title
            this.author = author
            this.thumbnail_url = cover
            this.genre = category
            this.description = desc
            this.status = status
        }
    }

    override fun chapterListRequest(manga: SManga): Request {
        val bookPath = normalizeBookPath(manga.url) ?: "/${manga.url.trim('/')}/"
        return GET("$baseUrl${bookPath}list.html", headers)
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val html = response.body?.string().orEmpty()
        val doc = Jsoup.parse(html, finalUrl)

        // Expand hidden middle chapters via quanben's JSONP endpoint if load_more() is present
        val callback = CALLBACK_REGEX.find(html)?.groupValues?.get(1)
        val bookId = LOAD_MORE_REGEX.find(html)?.groupValues?.get(1)
        if (!callback.isNullOrBlank() && !bookId.isNullOrBlank()) {
            val encodedB = quanbenEncode(callback)
            val jsonpUrl = "$baseUrl/index.php?c=book&a=list.jsonp&callback=$callback&book_id=$bookId&b=$encodedB"
            val jsonpHeaders = headers.newBuilder().set("Referer", finalUrl).build()
            val extraHtml = runCatching {
                rawClient.newCall(GET(jsonpUrl, jsonpHeaders)).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string().orEmpty()
                    val start = raw.indexOf('{')
                    val end = raw.lastIndexOf('}')
                    if (start < 0 || end <= start) return@use null
                    val obj = json.parseToJsonElement(raw.substring(start, end + 1)).jsonObject
                    obj["content"]?.jsonPrimitive?.content
                }
            }.getOrNull()

            if (!extraHtml.isNullOrBlank()) {
                val detailEl = doc.getElementById("detail")
                if (detailEl != null) {
                    detailEl.html(extraHtml)
                } else {
                    doc.body().append(extraHtml)
                }
            }
        }

        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()
        for (a in doc.select("ul.list3 li a[href*=/n/], a[href*=/n/]")) {
            val href = a.attr("href").trim()
            val relPath = normalizeChapterPath(href) ?: continue
            if (!seen.add(relPath)) continue
            val chTitle = a.selectFirst("span")?.text()?.trim()?.ifBlank { a.text().trim() }
                ?: a.text().trim()
            if (chTitle.isEmpty()) continue
            chapters.add(
                SChapter.create().apply {
                    url = relPath
                    name = chTitle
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
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        } catch (_: Throwable) {
            null
        } ?: return NovelChapter(
            chapter.name,
            listOf(NovelBlock.Paragraph("全本小说网章节加载失败，请检查网络连接后重试。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.selectFirst("h1.headline, h1")?.text()?.trim()
            ?.ifBlank { chapter.name } ?: chapter.name

        val contentEl = doc.getElementById("content")
        val blocks = if (contentEl != null) {
            contentEl.select("#ad, .ad, .ads, .chapter_ad, script, style, ins").remove()
            parseHtmlContainerToBlocks(contentEl, fullUrl, referer = fullUrl)
        } else {
            emptyList()
        }

        if (blocks.isEmpty()) {
            return NovelChapter(
                pageTitle,
                listOf(NovelBlock.Paragraph("未能提取到本章正文内容，请点击右上角 WebView 检查原网页。", indent = false)),
            )
        }
        return NovelChapter(title = pageTitle, blocks = blocks)
    }

    override fun isNoiseLine(line: String): Boolean {
        return line.contains("quanben.io") ||
            line.contains("全本小说网") ||
            line == "上一页" ||
            line == "下一页" ||
            line == "上一章" ||
            line == "下一章" ||
            line == "目录" ||
            line == "返回目录"
    }

    /**
     * Exact port of quanben.io's client-side `base64(_str)` parameter encoder for `list.jsonp`.
     */
    private fun quanbenEncode(input: String): String {
        val sb = StringBuilder(input.length * 3)
        for (ch in input) {
            val idx = STATIC_CHARS.indexOf(ch)
            val code = if (idx == -1) ch else STATIC_CHARS[(idx + 3) % STATIC_CHARS.length]
            sb.append(STATIC_CHARS[Random.nextInt(STATIC_CHARS.length)])
            sb.append(code)
            sb.append(STATIC_CHARS[Random.nextInt(STATIC_CHARS.length)])
        }
        return sb.toString()
    }

    private fun normalizeBookPath(raw: String): String? {
        val m = BOOK_PATH_REGEX.find(raw.trim()) ?: return null
        return "/n/${m.groupValues[1]}/"
    }

    private fun normalizeChapterPath(raw: String): String? {
        val m = CHAPTER_PATH_REGEX.find(raw.trim()) ?: return null
        return "/n/${m.groupValues[1]}/${m.groupValues[2]}.html"
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("关键词为空时下方分类生效"),
        CategoryFilter(),
    )

    private class CategoryFilter : Filter.Select<String>(
        "小说分类",
        arrayOf(
            "玄幻", "都市", "言情", "穿越", "青春", "仙侠",
            "灵异", "悬疑", "历史", "军事", "游戏", "竞技",
            "科幻", "职场", "官场", "现言", "耽美", "其它",
        ),
    ) {
        private val keys = arrayOf(
            "xuanhuan", "dushi", "yanqing", "chuanyue", "qingchun", "xianxia",
            "lingyi", "xuanyi", "lishi", "junshi", "youxi", "jingji",
            "kehuan", "zhichang", "guanchang", "xianyan", "danmei", "qita",
        )
        fun selectedValue(): String = keys.getOrElse(state) { "xuanhuan" }
    }

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val STATIC_CHARS =
            "PXhw7UT1B0a9kQDKZsjIASmOezxYG4CHo5Jyfg2b8FLpEvRr3WtVnlqMidu6cN"
        private val BOOK_PATH_REGEX = Regex("""/n/([^/]+)/?(?:\?.*)?$""")
        private val CHAPTER_PATH_REGEX = Regex("""/n/([^/]+)/(\d+)\.html""")
        private val CALLBACK_REGEX = Regex("""var\s+callback\s*=\s*['"]([^'"]+)['"]""")
        private val LOAD_MORE_REGEX = Regex("""load_more\(\s*['"]?(\d+)['"]?\s*\)""")
    }
}
