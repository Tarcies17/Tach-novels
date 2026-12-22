package eu.kanade.tachiyomi.extension.zh.lightnovel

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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jsoup.Jsoup

class LightNovel : BaseNovelHttpSource() {

    override val name = "轻之国度"
    override val lang = "zh"
    override val baseUrl = "https://www.lightnovel.fun"
    override val supportsLatest = true

    private val json: Json
        get() = Json.Default

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .set("Accept-Language", "zh-CN,zh;q=0.9")
        .set("Referer", "$baseUrl/cn")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/cn/category/lightnovel?sort=hot&page=$page", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseBookList(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/cn/category/lightnovel?page=$page", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseBookList(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            return GET("$baseUrl/cn/search?keyword=${urlEncode(trimmed)}&page=$page", headers)
        }

        var section = "/cn/category/lightnovel"
        var sort = "hot"
        filters.forEach { f ->
            when (f) {
                is SectionFilter -> section = f.selectedValue()
                is SortFilter -> sort = f.selectedValue()
                else -> Unit
            }
        }

        if (section == "/cn/rank") {
            return GET("$baseUrl/cn/rank", headers)
        }

        val sb = StringBuilder(baseUrl).append(section)
        var hasQuery = section.contains('?')
        if (sort.isNotEmpty() && !section.contains("type=new")) {
            sb.append(if (hasQuery) '&' else '?').append("sort=").append(sort)
            hasQuery = true
        }
        sb.append(if (hasQuery) '&' else '?').append("page=").append(page)
        return GET(sb.toString(), headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseBookList(response)

    private fun parseBookList(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val html = response.body?.string().orEmpty()
        val doc = Jsoup.parse(html, finalUrl)

        val mangas = ArrayList<SManga>()
        val seen = HashSet<String>()

        // 1. Category grid cards
        for (card in doc.select("article.category-book-card")) {
            val link = card.selectFirst("a[href*=/book/]") ?: continue
            val bookId = BOOK_ID_REGEX.find(link.attr("href"))?.groupValues?.get(1) ?: continue
            val relUrl = "/cn/book/$bookId"
            if (!seen.add(relUrl)) continue

            val title = card.selectFirst("h3")?.text()?.trim()
                ?.ifBlank { card.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                .orEmpty()
            if (title.isEmpty()) continue

            val author = card.selectFirst(".category-book-meta span")?.text()?.trim()
                ?.takeIf { it.isNotEmpty() && !it.contains("前") && !it.contains("刚刚") }
            val rawCover = card.selectFirst("img.pc-book-cover-img, img")?.let { extractImageUrl(it, finalUrl) }
            val cover = rawCover?.takeIf { !it.contains("default_article_cover") }
                ?: buildVirtualCoverUrl(title, author.orEmpty(), "轻之国度")

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    this.author = author
                    thumbnail_url = cover
                }
            )
        }

        // 2. Search result rows
        if (mangas.isEmpty()) {
            for (row in doc.select("article.search-book-row")) {
                val link = row.selectFirst("a.search-book-link[href*=/book/], a[href*=/book/]") ?: continue
                val bookId = BOOK_ID_REGEX.find(link.attr("href"))?.groupValues?.get(1) ?: continue
                val relUrl = "/cn/book/$bookId"
                if (!seen.add(relUrl)) continue

                val title = row.selectFirst("h2, h3")?.text()?.trim().orEmpty()
                if (title.isEmpty()) continue

                val rawCover = row.selectFirst("img")?.let { extractImageUrl(it, finalUrl) }
                val cover = rawCover?.takeIf { !it.contains("default_article_cover") }
                    ?: buildVirtualCoverUrl(title, "", "轻之国度")

                mangas.add(
                    SManga.create().apply {
                        url = relUrl
                        this.title = title
                        thumbnail_url = cover
                    }
                )
            }
        }

        // 3. Rank grid cards
        if (mangas.isEmpty()) {
            for (card in doc.select("a.rank-card[href*=/book/]")) {
                val bookId = BOOK_ID_REGEX.find(card.attr("href"))?.groupValues?.get(1) ?: continue
                val relUrl = "/cn/book/$bookId"
                if (!seen.add(relUrl)) continue

                val title = card.selectFirst("h3")?.text()?.trim()
                    ?.ifBlank { card.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                    .orEmpty()
                if (title.isEmpty()) continue

                val rawCover = card.selectFirst("img.pc-book-cover-img, img")?.let { extractImageUrl(it, finalUrl) }
                val cover = rawCover?.takeIf { !it.contains("default_article_cover") }
                    ?: buildVirtualCoverUrl(title, "", "轻之国度")

                mangas.add(
                    SManga.create().apply {
                        url = relUrl
                        this.title = title
                        thumbnail_url = cover
                    }
                )
            }
        }

        val hasNext = when {
            finalUrl.contains("/rank") -> false
            finalUrl.contains("/search") -> mangas.size >= 18
            else -> mangas.size >= 24
        }
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val h1 = doc.selectFirst("h1")
        val title = h1?.text()?.trim().orEmpty()

        var authorName: String? = null
        var artistName: String? = null
        var statusRaw = ""
        for (span in doc.select(".detail-info-line span")) {
            val text = span.text().trim()
            val value = span.selectFirst("strong")?.text()?.trim()
                ?: text.substringAfter("：", text.substringAfter(":", "")).trim()
            if (value.isEmpty() || value == "未知") continue
            when {
                text.startsWith("作者") -> authorName = value
                text.startsWith("插画") || text.startsWith("插畫") -> artistName = value
                text.startsWith("状态") || text.startsWith("狀態") -> statusRaw = value
            }
        }

        val tags = doc.select(".detail-tag-row a")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val summary = h1?.nextElementSibling()?.takeIf { it.tagName() == "p" }?.text()?.trim()
            ?.ifBlank { doc.selectFirst("meta[name=description]")?.attr("content")?.trim().orEmpty() }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim().orEmpty()

        val rawCover = doc.selectFirst("img.pc-book-cover-img")?.let { extractImageUrl(it, finalUrl) }
            ?.takeIf { !it.contains("default_article_cover") }
        val cover = rawCover ?: buildVirtualCoverUrl(title, authorName.orEmpty(), "轻之国度")

        val status = when {
            statusRaw.contains("完结") || statusRaw.contains("完結") -> SManga.COMPLETED
            statusRaw.contains("连载") || statusRaw.contains("連載") -> SManga.ONGOING
            else -> SManga.UNKNOWN
        }

        return SManga.create().apply {
            this.title = title
            this.author = authorName
            this.artist = artistName
            this.genre = tags.joinToString(", ")
            this.description = summary
            this.status = status
            this.thumbnail_url = cover
        }
    }

    override fun chapterListRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val html = response.body?.string().orEmpty()
        val bookId = BOOK_ID_REGEX.find(finalUrl)?.groupValues?.get(1)

        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()

        if (bookId != null) {
            val volumes = fetchAllVolumes(bookId)
            val maxVols = if (volumes.size > 50) 50 else volumes.size
            for (i in 0 until maxVols) {
                val (volId, volTitle) = volumes[i]
                val volChapters = fetchVolumeChapters(bookId, volId)
                for (chObj in volChapters) {
                    val cid = chObj.str("chapter_id").ifBlank { chObj.str("id") }
                    if (cid.isEmpty()) continue
                    val relUrl = "/cn/reader/$bookId/$cid"
                    if (!seen.add(relUrl)) continue

                    val chTitle = chObj.str("title").ifBlank { "第${chapters.size + 1}章" }
                    val isLocked = (chObj.intVal("locked") == 1 || chObj.boolVal("locked") == true) &&
                        chObj.intVal("unlocked") != 1 &&
                        chObj.boolVal("unlocked") != true

                    val baseName = if (volTitle.isNotEmpty() && !chTitle.startsWith(volTitle)) {
                        "$volTitle · $chTitle"
                    } else {
                        chTitle
                    }
                    val fullName = if (isLocked) "$baseName [需金币/登录]" else baseName

                    chapters.add(
                        SChapter.create().apply {
                            url = relUrl
                            name = fullName
                        }
                    )
                }
            }
        }

        // Fallback to SSR HTML Volume 1 chapters if pc-proxy API returns empty
        if (chapters.isEmpty()) {
            val doc = Jsoup.parse(html, finalUrl)
            val activeVol = doc.selectFirst("button.volume-tab.active")?.text()?.trim().orEmpty()
            for (a in doc.select("a.chapter[href*=/reader/], a[href*=/reader/]")) {
                val m = READER_ID_REGEX.find(a.attr("href")) ?: continue
                val bid = m.groupValues[1]
                val cid = m.groupValues[2]
                val relUrl = "/cn/reader/$bid/$cid"
                if (!seen.add(relUrl)) continue
                val chTitle = a.text().trim()
                if (chTitle.isEmpty()) continue
                chapters.add(
                    SChapter.create().apply {
                        url = relUrl
                        name = if (activeVol.isNotEmpty() && !chTitle.startsWith(activeVol)) {
                            "$activeVol · $chTitle"
                        } else {
                            chTitle
                        }
                    }
                )
            }
        }

        chapters.forEachIndexed { idx, ch -> ch.chapter_number = (idx + 1).toFloat() }
        chapters.reverse()
        return chapters
    }

    private fun fetchAllVolumes(bookId: String): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        val seenIds = HashSet<String>()
        for (page in 1..4) {
            val body = """{"book_id":"$bookId","page":$page,"pageSize":50,"page_size":50}"""
            val data = postProxyJson("/api/new-content-read/get-book-volumes", body, "$baseUrl/cn/book/$bookId")
                ?: break
            val list = data.arr("list") ?: data.arr("items") ?: break
            var added = 0
            for (el in list) {
                val obj = el.asObj() ?: continue
                val vid = obj.str("volume_id").ifBlank { obj.str("id") }
                if (vid.isEmpty() || !seenIds.add(vid)) continue
                val vTitle = obj.str("title").ifBlank { obj.str("name") }
                result.add(vid to vTitle)
                added++
            }
            val hasMore = data.boolVal("has_more") ?: data.boolVal("hasMore") ?: (added >= 50)
            if (!hasMore || added == 0) break
        }
        return result
    }

    private fun fetchVolumeChapters(bookId: String, volumeId: String): List<JsonObject> {
        val result = ArrayList<JsonObject>()
        for (page in 1..3) {
            val body = """{"book_id":"$bookId","volume_id":"$volumeId","page":$page,"pageSize":100,"page_size":100}"""
            val data = postProxyJson("/api/new-content-read/get-volume-chapters", body, "$baseUrl/cn/book/$bookId")
                ?: break
            val list = data.arr("list") ?: data.arr("items") ?: break
            var added = 0
            for (el in list) {
                val obj = el.asObj() ?: continue
                result.add(obj)
                added++
            }
            val hasMore = data.boolVal("has_more") ?: data.boolVal("hasMore") ?: (added >= 100)
            if (!hasMore || added == 0) break
        }
        return result
    }

    private fun postProxyJson(apiPath: String, jsonBody: String, referer: String): JsonObject? {
        return try {
            val reqBody = jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("$baseUrl/api/pc-proxy$apiPath")
                .post(reqBody)
                .headers(
                    headers.newBuilder()
                        .set("Accept", "application/json")
                        .set("Content-Type", "application/json")
                        .set("Origin", baseUrl)
                        .set("Referer", referer)
                        .build()
                )
                .build()
            val resp = rawClient.newCall(req).execute()
            val text = try {
                if (resp.isSuccessful) resp.body?.string() else null
            } finally {
                resp.close()
            }
            if (text.isNullOrBlank()) return null
            val root = json.parseToJsonElement(text).asObj() ?: return null
            if (root.intVal("code") != null && root.intVal("code") != 0) return null
            root.obj("data") ?: root.obj("d") ?: root
        } catch (_: Throwable) {
            null
        }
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
            listOf(NovelBlock.Paragraph("轻之国度章节加载失败，请检查网络连接后重试。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.selectFirst("section.reader-body h1, h1")?.text()?.trim()
            ?.ifBlank { chapter.name } ?: chapter.name

        val contentEl = doc.selectFirst("div.reader-text")
        val blocks = if (contentEl != null) {
            parseHtmlContainerToBlocks(contentEl, fullUrl, referer = "$baseUrl/")
        } else {
            emptyList()
        }

        if (blocks.isEmpty()) {
            val needsAuth = html.contains("解锁") || html.contains("金币") || html.contains("登录后继续")
            val msg = if (needsAuth) {
                "本章节在轻之国度需要登录账号或使用金币解锁。请点击右上角 WebView 图标打开原网页登录后查看。"
            } else {
                "未能提取到本章正文内容，请点击右上角 WebView 图标检查原网页。"
            }
            return NovelChapter(pageTitle, listOf(NovelBlock.Paragraph(msg, indent = false)))
        }
        return NovelChapter(title = pageTitle, blocks = blocks)
    }

    private fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
    private fun JsonObject.intVal(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.boolVal(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.str(key: String): String {
        val p = this[key] as? JsonPrimitive ?: return ""
        return if (p.isString) p.content.trim() else p.content.takeUnless { it == "null" }?.trim().orEmpty()
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("关键词留空时下方分区与排序生效"),
        SectionFilter(),
        SortFilter(),
    )

    private class SectionFilter : Filter.Select<String>(
        "分区",
        arrayOf("轻小说", "综合热度榜", "新书速递", "原创轻小说", "同人作品", "EPUB专区"),
    ) {
        private val keys = arrayOf(
            "/cn/category/lightnovel",
            "/cn/rank",
            "/cn/category/3/106?type=new",
            "/cn/category/original",
            "/cn/category/doujin",
            "/cn/category/epub",
        )
        fun selectedValue(): String = keys.getOrElse(state) { "/cn/category/lightnovel" }
    }

    private class SortFilter : Filter.Select<String>(
        "排序方式",
        arrayOf("按热度", "最新更新"),
    ) {
        private val keys = arrayOf("hot", "")
        fun selectedValue(): String = keys.getOrElse(state) { "hot" }
    }

    companion object {
        private val BOOK_ID_REGEX = Regex("""/book/(\d+)""")
        private val READER_ID_REGEX = Regex("""/reader/(\d+)/(\d+)""")
    }
}
