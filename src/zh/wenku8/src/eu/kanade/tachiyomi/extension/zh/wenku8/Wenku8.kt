package eu.kanade.tachiyomi.extension.zh.wenku8

import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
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

class Wenku8 : BaseNovelHttpSource() {

    override val name = "轻小说文库"
    override val lang = "zh"
    override val supportsLatest = true

    override val baseUrl: String
        get() = preferences.getString(PREF_NODE, DEFAULT_NODE) ?: DEFAULT_NODE

    private val isTraditional: Boolean
        get() = preferences.getString(PREF_CHARSET, "gbk") == "big5"

    private val charsetParam: String
        get() = if (isTraditional) "big5" else "gbk"

    private val responseCharset: Charset
        get() = if (isTraditional) {
            runCatching { Charset.forName("Big5-HKSCS") }.getOrElse { Charset.forName("Big5") }
        } else {
            Charset.forName("GBK")
        }

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .set("Accept-Language", "zh-CN,zh;q=0.9,zh-TW;q=0.8")
        .set("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/modules/article/toplist.php?sort=allvisit&page=$page&charset=$charsetParam", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseListResponse(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/modules/article/toplist.php?sort=lastupdate&page=$page&charset=$charsetParam", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseListResponse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        var searchType = "articlename"
        var rank = "allvisit"
        var tag = ""

        filters.forEach { f ->
            when (f) {
                is SearchTypeFilter -> searchType = f.selectedValue()
                is RankFilter -> rank = f.selectedValue()
                is TagFilter -> tag = f.selectedValue()
                else -> Unit
            }
        }

        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            val encoded = URLEncoder.encode(trimmed, responseCharset.name())
            return GET(
                "$baseUrl/modules/article/search.php?searchtype=$searchType&searchkey=$encoded&page=$page&charset=$charsetParam",
                headers,
            )
        }

        val url = if (tag.isNotEmpty()) {
            val encodedTag = URLEncoder.encode(tag, responseCharset.name())
            "$baseUrl/modules/article/tags.php?t=$encodedTag&v=0&page=$page&charset=$charsetParam"
        } else {
            "$baseUrl/modules/article/toplist.php?sort=$rank&page=$page&charset=$charsetParam"
        }
        return GET(url, headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseListResponse(response)

    private fun parseListResponse(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val html = decodeBytes(response.body?.bytes() ?: ByteArray(0))
        throwIfCloudflareBlocked(response.code, html)
        val doc = Jsoup.parse(html, finalUrl)

        // Check if Wenku8 redirected single search hit directly to /book/{aid}.htm or articleinfo.php
        val single = parseSingleBookIfDetail(doc, finalUrl)
        if (single != null) {
            return MangasPage(listOf(single), false)
        }

        val content = doc.getElementById("content") ?: return MangasPage(emptyList(), false)
        val cards = content.select("div[style*=width:373px], div[style*=float:left][style*=136px]")
        val mangas = ArrayList<SManga>(cards.size)
        val seen = HashSet<String>()

        for (card in cards) {
            val anchor = card.selectFirst("a[href*=/book/], a[href*=articleinfo]") ?: continue
            val rawHref = anchor.attr("href").trim()
            val aid = extractAid(rawHref) ?: continue
            val relUrl = "/book/$aid.htm"
            if (!seen.add(relUrl)) continue

            val title = anchor.attr("title").trim()
                .ifBlank { card.selectFirst("b a, b")?.text()?.trim().orEmpty() }
                .ifBlank { anchor.text().trim() }
            if (title.isEmpty()) continue

            val imgSrc = card.selectFirst("img")?.attr("src")?.trim().orEmpty()
            val cover = normalizeWenku8Image(imgSrc)

            val authorText = card.select("p").firstOrNull { it.text().contains("作者") }
                ?.text()?.substringAfter("作者:")?.substringAfter("作者：")?.substringBefore("/")?.trim()

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    thumbnail_url = cover
                    author = authorText
                }
            )
        }

        val hasNext = doc.selectFirst("a.next, #pagelink a.next") != null
        return MangasPage(mangas, hasNext)
    }

    private fun parseSingleBookIfDetail(doc: Document, url: String): SManga? {
        if (!url.contains("/book/") && !url.contains("articleinfo.php")) {
            val hasBookTitle = doc.selectFirst("#content table span b") != null &&
                doc.selectFirst("#content div[style*=width:373px]") == null &&
                doc.selectFirst("a[href*=index.htm], a[href*=addbookcase]") != null
            if (!hasBookTitle) return null
        }
        val aid = extractAid(url)
            ?: doc.selectFirst("a[href*=bid=]")?.attr("href")?.let { extractAid(it) }
            ?: doc.selectFirst("a[href*=/novel/]")?.attr("href")?.let { extractAid(it) }
            ?: return null
        return parseDetailDoc(doc).apply {
            this.url = "/book/$aid.htm"
        }
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET("${resolveUrl(baseUrl, manga.url)}?charset=$charsetParam", headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val html = decodeBytes(response.body?.bytes() ?: ByteArray(0))
        throwIfCloudflareBlocked(response.code, html)
        val doc = Jsoup.parse(html, response.request.url.toString())
        return parseDetailDoc(doc)
    }

    private fun parseDetailDoc(doc: Document): SManga {
        val content = doc.getElementById("content")
        val tables = content?.select("table")
        val topTable = tables?.firstOrNull()
        val title = topTable?.selectFirst("span b")?.text()?.trim()
            ?: doc.title().substringBefore("_").substringBefore("-").trim()

        val metaTds = topTable?.select("tr")?.getOrNull(2)?.select("td")
        val author = metaTds?.getOrNull(1)?.text()?.substringAfter("：")?.substringAfter(":")?.trim()
        val statusRaw = metaTds?.getOrNull(2)?.text()?.substringAfter("：")?.substringAfter(":")?.trim().orEmpty()
        val status = when {
            statusRaw.contains("完结") || statusRaw.contains("完結") -> SManga.COMPLETED
            statusRaw.contains("连载") || statusRaw.contains("連載") -> SManga.ONGOING
            else -> SManga.UNKNOWN
        }

        val imgSrc = content?.selectFirst("img[src*=img.wenku8], img[src*=image/]")?.attr("src")
            ?: content?.selectFirst("img")?.attr("src").orEmpty()
        val cover = normalizeWenku8Image(imgSrc)

        val infoTable = tables?.getOrNull(2)
        val infoSpans = infoTable?.select("td")?.getOrNull(1)?.select("span")
        val tagRaw = infoSpans?.getOrNull(0)?.text()?.substringAfter("：")?.substringAfter(":")?.trim().orEmpty()
        val genres = tagRaw.split(Regex("[\\s,，/]+")).filter { it.isNotBlank() }

        val introEl = infoSpans?.lastOrNull()
        val description = introEl?.text()?.trim()
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
            ?: ""

        return SManga.create().apply {
            this.title = title
            this.author = author
            this.thumbnail_url = cover
            this.status = status
            this.genre = genres.joinToString(", ")
            this.description = description
        }
    }

    override fun chapterListRequest(manga: SManga): Request {
        val aid = extractAid(manga.url)?.toIntOrNull()
            ?: throw Exception("无法解析轻小说文库书籍 ID: ${manga.url}")
        val bucket = aid / 1000
        return GET("$baseUrl/novel/$bucket/$aid/index.htm?charset=$charsetParam", headers)
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val aid = extractAid(finalUrl) ?: ""
        val bucket = (aid.toIntOrNull() ?: 0) / 1000
        val html = decodeBytes(response.body?.bytes() ?: ByteArray(0))
        val isCfBlocked = isCloudflareChallenge(response.code, html)
        val doc = Jsoup.parse(html, finalUrl)

        val chapters = ArrayList<SChapter>()
        var currentVolume = ""

        val cells = doc.select("table.css td")
        for (td in cells) {
            if (td.hasClass("vcss")) {
                currentVolume = td.text().trim()
                continue
            }
            if (td.hasClass("ccss")) {
                val a = td.selectFirst("a") ?: continue
                val href = a.attr("href").trim()
                val chName = a.text().trim()
                if (href.isEmpty() || chName.isEmpty()) continue
                val cid = href.substringAfterLast('/').substringBefore(".htm")
                val fullName = if (currentVolume.isNotEmpty()) "$currentVolume · $chName" else chName
                chapters.add(
                    SChapter.create().apply {
                        url = "/novel/$bucket/$aid/$cid.htm"
                        name = fullName
                    }
                )
            }
        }

        // Fallback to App XML API if web TOC was blocked or copyright-removed
        if (chapters.isEmpty() && aid.isNotEmpty()) {
            val xml = callAppApi("action=book&do=list&aid=$aid&t=${if (isTraditional) 1 else 0}")
            if (!xml.isNullOrBlank()) {
                val xmlDoc = Jsoup.parse(xml, "", org.jsoup.parser.Parser.xmlParser())
                for (vol in xmlDoc.select("volume")) {
                    val vName = vol.ownText().trim()
                    for (ch in vol.select("chapter")) {
                        val cid = ch.attr("cid").trim()
                        val cName = ch.text().trim()
                        if (cid.isEmpty() || cName.isEmpty()) continue
                        chapters.add(
                            SChapter.create().apply {
                                url = "/novel/$bucket/$aid/$cid.htm"
                                name = if (vName.isNotEmpty()) "$vName · $cName" else cName
                            }
                        )
                    }
                }
            }
        }

        if (chapters.isEmpty() && isCfBlocked) {
            throwExceptionForCloudflare(html)
        }

        chapters.forEachIndexed { i, c -> c.chapter_number = (i + 1).toFloat() }
        chapters.reverse()
        return chapters
    }

    override fun loadNovelChapter(chapter: SChapter): NovelChapter {
        val fullUrl = "${resolveUrl(baseUrl, chapter.url)}?charset=$charsetParam"
        val match = NOVEL_CHAPTER_REGEX.find(chapter.url)
        val aid = match?.groupValues?.get(1)
        val cid = match?.groupValues?.get(2)

        var lastCode = 0
        var lastHtml = ""
        val html = try {
            rawClient.newCall(GET(fullUrl, headers)).execute().use { resp ->
                lastCode = resp.code
                val text = decodeBytes(resp.body?.bytes() ?: ByteArray(0))
                lastHtml = text
                if (!resp.isSuccessful) null else text
            }
        } catch (_: Throwable) {
            null
        }

        val blocks = ArrayList<NovelBlock>()
        var title = chapter.name

        if (html != null) {
            val doc = Jsoup.parse(html, fullUrl)
            val hTitle = doc.selectFirst("#title")?.text()?.trim()
            if (!hTitle.isNullOrBlank()) title = hTitle

            val content = doc.getElementById("content")
            val textPreview = content?.text().orEmpty()
            val isCopyrightBlocked = textPreview.contains("因版权问题") ||
                textPreview.contains("因版權問題") ||
                textPreview.contains("不再提供该小说的阅读") ||
                textPreview.contains("不再提供該小說的閱讀")

            if (content != null && !isCopyrightBlocked) {
                content.select("#contentdp, script, style").remove()
                val parsed = parseHtmlContainerToBlocks(content, fullUrl, referer = "$baseUrl/")
                for (b in parsed) {
                    if (b is NovelBlock.Image) {
                        blocks.add(b.copy(url = rewriteImageMirror(b.url)))
                    } else {
                        blocks.add(b)
                    }
                }
            }
        }

        // Fallback to Wenku8 App API for off-shelf / copyright-hidden chapters
        if (blocks.isEmpty() && !aid.isNullOrBlank() && !cid.isNullOrBlank()) {
            val appText = callAppApi("action=book&do=text&aid=$aid&cid=$cid&t=${if (isTraditional) 1 else 0}")
            if (!appText.isNullOrBlank() && !appText.contains("<html>")) {
                parseAppApiText(appText, blocks)
            }
        }

        if (blocks.isEmpty()) {
            val isIpBlock = lastHtml.contains("Attention Required!", ignoreCase = true) ||
                lastHtml.contains("Sorry, you have been blocked", ignoreCase = true)
            val isCf = isCloudflareChallenge(lastCode, lastHtml)
            val reason = when {
                isIpBlock -> "Cloudflare 直接封禁了当前网络 IP（Attention Required / 403），即使在 WebView 中也无法通过验证。请切换代理节点/网络环境后再试。"
                isCf -> "本章触发了 Cloudflare 验证。已自动同步 WebView User-Agent；请点击右上角 WebView 图标打开 $baseUrl 完成一次验证后下拉刷新。"
                else -> "本章暂无法直接加载（可能需登录轻小说文库、或该书已在网页端版权下架）。"
            }
            blocks.add(NovelBlock.Paragraph(reason, indent = false))
            blocks.add(
                NovelBlock.Paragraph(
                    "替代阅读建议：轻小说文库目前 Cloudflare 防护较严，也可直接使用本仓库中的【轻之国度】、【哔哩轻小说】、【哔哩轻小说文库】或【轻小说百科】免费阅读同一本书。",
                    indent = false,
                )
            )
        }

        return NovelChapter(title = title, blocks = blocks)
    }

    private fun parseAppApiText(raw: String, out: MutableList<NovelBlock>) {
        val imgRegex = Regex("<!--image-->(.*?)<!--image-->")
        var lastIdx = 0
        for (m in imgRegex.findAll(raw)) {
            val before = raw.substring(lastIdx, m.range.first)
            appendPlainLines(before, out)
            val imgUrl = rewriteImageMirror(m.groupValues[1].trim())
            if (imgUrl.isNotEmpty()) {
                out.add(NovelBlock.Image(imgUrl, referer = "$baseUrl/"))
            }
            lastIdx = m.range.last + 1
        }
        if (lastIdx < raw.length) {
            appendPlainLines(raw.substring(lastIdx), out)
        }
    }

    private fun appendPlainLines(text: String, out: MutableList<NovelBlock>) {
        for (line in text.split('\n')) {
            val cleaned = line.trim()
            if (cleaned.isNotEmpty() && !isNoiseLine(cleaned)) {
                out.add(NovelBlock.Paragraph(cleaned))
            }
        }
    }

    private fun callAppApi(param: String): String? {
        val endpoint = preferences.getString(PREF_APP_API, DEFAULT_APP_API)?.trim().orEmpty()
        if (endpoint.isEmpty()) return null
        return try {
            val encoded = encodeBase64(param.toByteArray(Charsets.UTF_8))
            val body = FormBody.Builder()
                .add("appver", "1.18")
                .add("request", encoded)
                .add("timetoken", System.currentTimeMillis().toString())
                .build()
            val req = Request.Builder()
                .url(endpoint)
                .post(body)
                .header("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 14; Pixel 8)")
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

    private fun encodeBase64(data: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val hasB1 = i + 1 < data.size
            val hasB2 = i + 2 < data.size
            val b1 = if (hasB1) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) data[i + 2].toInt() and 0xFF else 0
            sb.append(alphabet[(b0 ushr 2) and 0x3F])
            sb.append(alphabet[((b0 shl 4) or (b1 ushr 4)) and 0x3F])
            sb.append(if (hasB1) alphabet[((b1 shl 2) or (b2 ushr 6)) and 0x3F] else '=')
            sb.append(if (hasB2) alphabet[b2 and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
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
            throwExceptionForCloudflare(html)
        }
    }

    private fun throwExceptionForCloudflare(html: String): Nothing {
        if (html.contains("Attention Required!", ignoreCase = true) ||
            html.contains("Sorry, you have been blocked", ignoreCase = true)
        ) {
            throw Exception("轻小说文库返回 Cloudflare 403 封禁 (Attention Required)，请切换网络/代理节点后重试")
        }
        throw Exception("需进行 Cloudflare 验证：请在 WebView 中打开 $baseUrl 完成验证后刷新")
    }

    private fun decodeBytes(bytes: ByteArray): String = String(bytes, responseCharset)

    private fun normalizeWenku8Image(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (s == "/images/noimg.jpg") return "$baseUrl/modules/article/images/nocover.jpg"
        val resolved = resolveUrl(baseUrl, s).replace("http://", "https://")
        return rewriteImageMirror(resolved)
    }

    private fun rewriteImageMirror(url: String): String {
        val useMirror = preferences.getBoolean(PREF_PIC_MIRROR, true)
        if (!useMirror) return url
        return if (url.contains("pic.wenku8.com")) {
            url.replace("pic.wenku8.com", "pic.777743.xyz")
        } else {
            url
        }
    }

    private fun extractAid(url: String): String? {
        BOOK_ID_REGEX.find(url)?.let { return it.groupValues[1] }
        NOVEL_ID_REGEX.find(url)?.let { return it.groupValues[1] }
        QUERY_AID_REGEX.find(url)?.let { return it.groupValues[1] }
        return null
    }

    override fun isNoiseLine(line: String): Boolean {
        return line.startsWith("本文来自 轻小说文库") ||
            line.startsWith("本文來自 輕小說文庫") ||
            line.contains("http://www.wenku8.com") ||
            line.contains("https://www.wenku8.net")
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("关键词搜索时可选择搜索类型；留空时使用下方榜单/标签"),
        SearchTypeFilter(),
        RankFilter(),
        TagFilter(),
    )

    private class SearchTypeFilter : Filter.Select<String>(
        "搜索方式",
        arrayOf("按书名搜索", "按作者搜索"),
    ) {
        fun selectedValue(): String = if (state == 1) "author" else "articlename"
    }

    private class RankFilter : Filter.Select<String>(
        "排行榜",
        arrayOf("总点击榜", "总推荐榜", "月点击榜", "周点击榜", "总收藏榜", "最新入库", "最近更新", "动画化作品"),
    ) {
        private val keys = arrayOf("allvisit", "allvote", "monthvisit", "weekvisit", "goodnum", "postdate", "lastupdate", "anime")
        fun selectedValue(): String = keys.getOrElse(state) { "allvisit" }
    }

    private class TagFilter : Filter.Select<String>(
        "热门标签",
        arrayOf("全部 (使用上方榜单)", "校园", "青春", "恋爱", "治愈", "奇幻", "魔法", "异界", "穿越", "后宫", "百合", "悬疑", "科幻", "搞笑"),
    ) {
        fun selectedValue(): String = if (state == 0) "" else values[state]
    }

    override fun setupExtraPreferences(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_NODE
            title = "轻小说文库节点域名"
            entries = arrayOf("www.wenku8.net (主站 · 推荐)", "www.wenku8.cc (301 跳转至 .net)", "www.wenku8.com (301 跳转至 .net)")
            entryValues = arrayOf("https://www.wenku8.net", "https://www.wenku8.cc", "https://www.wenku8.com")
            setDefaultValue(DEFAULT_NODE)
            summary = "%s"
        }.let(screen::addPreference)

        ListPreference(screen.context).apply {
            key = PREF_CHARSET
            title = "简繁版本"
            entries = arrayOf("简体中文 (GBK)", "繁体中文 (Big5)")
            entryValues = arrayOf("gbk", "big5")
            setDefaultValue("gbk")
            summary = "%s"
        }.let(screen::addPreference)

        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_PIC_MIRROR
            title = "插图使用 pic.777743.xyz 镜像加速"
            summary = "修复部分地区无法加载 pic.wenku8.com 插图的问题"
            setDefaultValue(true)
        }.let(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = PREF_APP_API
            title = "下架书 App API / 中继地址"
            summary = "当网页端提示版权下架时尝试该接口（留空则禁用）"
            setDefaultValue(DEFAULT_APP_API)
        }.let(screen::addPreference)
    }

    companion object {
        private const val PREF_NODE = "wenku8_node"
        private const val PREF_CHARSET = "wenku8_charset"
        private const val PREF_PIC_MIRROR = "wenku8_pic_mirror"
        private const val PREF_APP_API = "wenku8_app_api"

        private const val DEFAULT_NODE = "https://www.wenku8.net"
        private const val DEFAULT_APP_API = "http://app.wenku8.com/android.php"

        private val BOOK_ID_REGEX = Regex("""/book/(\d+)\.htm""")
        private val NOVEL_ID_REGEX = Regex("""/novel/\d+/(\d+)/""")
        private val QUERY_AID_REGEX = Regex("""[?&](?:id|aid|bid)=(\d+)""")
        private val NOVEL_CHAPTER_REGEX = Regex("""/novel/\d+/(\d+)/(\d+)\.htm""")
    }
}
