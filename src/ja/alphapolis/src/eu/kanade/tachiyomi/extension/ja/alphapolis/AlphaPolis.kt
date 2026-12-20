package eu.kanade.tachiyomi.extension.ja.alphapolis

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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.net.URLDecoder

class AlphaPolis : BaseNovelHttpSource() {

    override val name = "アルファポリス"
    override val lang = "ja"
    override val baseUrl = "https://www.alphapolis.co.jp"
    override val supportsLatest = true

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val keepRuby: Boolean
        get() = preferences.getBoolean(PREF_KEEP_RUBY, false)

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .set("Accept-Language", "ja,zh-CN;q=0.8,en;q=0.5")
        .set("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/novel/index?sort=access&page=$page", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseNovelList(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/novel/index?sort=content.last_episode_up_time&page=$page", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseNovelList(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            return GET("$baseUrl/search?category=novel&query=${urlEncode(trimmed)}&page=$page", headers)
        }

        var sort = "access"
        var status = ""
        filters.forEach { f ->
            when (f) {
                is SortFilter -> sort = f.selectedValue()
                is StatusFilter -> status = f.selectedValue()
                else -> Unit
            }
        }
        val sb = StringBuilder("$baseUrl/novel/index?sort=$sort&page=$page")
        if (status.isNotEmpty()) sb.append("&complete=$status")
        return GET(sb.toString(), headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseNovelList(response)

    private fun parseNovelList(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val mangas = ArrayList<SManga>()
        val seen = HashSet<String>()

        for (a in doc.select("a[href*=/novel/]")) {
            val m = NOVEL_PATH_REGEX.find(a.attr("href")) ?: continue
            val relUrl = "/novel/${m.groupValues[1]}/${m.groupValues[2]}"
            if (!seen.add(relUrl)) continue

            val card = a.closest(".c-content, .content-main, .section, li, article") ?: a.parent()
            val img = card?.selectFirst("img") ?: a.selectFirst("img")
            val title = img?.attr("alt")?.trim()?.takeIf { it.isNotEmpty() }
                ?: card?.selectFirst(".c-content__title, h2, h3, .title a")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?: a.text().trim()
            if (title.isEmpty() || title == "詳細" || title == "読む") continue

            val cover = img?.let { extractImageUrl(it, finalUrl) }
                ?.takeIf { !it.contains("no_image") }
                ?: buildVirtualCoverUrl(title, "", "アルファポリス")
            val author = card?.selectFirst(".author a, .c-content__author a, a[href*=/author/]")?.text()?.trim()

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    this.author = author
                    thumbnail_url = cover
                }
            )
        }

        val hasNext = doc.selectFirst("a[rel=next], .pagination .next a, a:contains(次へ)") != null || mangas.size >= 20
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val title = doc.selectFirst("h1.title, h1, .content-main h2")?.text()?.trim()
            ?: doc.title().substringBefore("|").trim()
        val author = doc.selectFirst(".author a, .c-content-header__author a, a[href*=/author/]")?.text()?.trim()
        val rawCover = doc.selectFirst(".cover img, img[src*=cover]")?.let { extractImageUrl(it, finalUrl) }
        val cover = rawCover?.takeIf { !it.contains("no_image") }
            ?: buildVirtualCoverUrl(title, author.orEmpty(), "アルファポリス")
        val intro = doc.selectFirst(".abstract, .c-content-header__abstract, meta[name=description]")
            ?.let { if (it.tagName() == "meta") it.attr("content") else it.text() }
            ?.trim().orEmpty()
        val tags = doc.select(".content-tag a, .tag a, .c-tag a")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val statusText = doc.select(".content-statuses, .status, .c-content-header").text()
        val status = when {
            statusText.contains("完結") -> SManga.COMPLETED
            statusText.contains("連載") -> SManga.ONGOING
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
        val html = response.body?.string().orEmpty()
        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()

        // AlphaPolis embeds the full episode list as JSON in the work page HTML
        val epMatch = EPISODES_JSON_REGEX.find(html)
        if (epMatch != null) {
            val arr = runCatching { json.parseToJsonElement(epMatch.groupValues[1]).jsonArray }.getOrNull()
            if (arr != null) {
                for (el in arr) {
                    val obj = el.jsonObject
                    val isPublic = obj["isPublic"]?.jsonPrimitive?.booleanOrNull ?: true
                    if (!isPublic) continue
                    val rawUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.replace("\\/", "/")?.trim().orEmpty()
                    val epTitle = obj["mainTitle"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (rawUrl.isEmpty() || epTitle.isEmpty() || !seen.add(rawUrl)) continue
                    val chTitle = obj["chapter"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val isRental = obj["rental"] != null && obj["rental"].toString() != "null"
                    val rentalTag = if (isRental) " [レンタル]" else ""
                    val fullName = if (chTitle.isNotEmpty()) "$chTitle · $epTitle$rentalTag" else "$epTitle$rentalTag"
                    chapters.add(
                        SChapter.create().apply {
                            url = rawUrl
                            name = fullName
                        }
                    )
                }
            }
        }

        // Fallback to plain anchor scan
        if (chapters.isEmpty()) {
            val doc = Jsoup.parse(html, finalUrl)
            for (a in doc.select("a[href*=/episode/]")) {
                val href = a.attr("href").trim()
                val rel = if (href.startsWith("http")) "/" + href.substringAfter("://").substringAfter("/") else href
                if (!EPISODE_URL_REGEX.containsMatchIn(rel) || !seen.add(rel)) continue
                val title = a.text().trim()
                if (title.isEmpty()) continue
                chapters.add(
                    SChapter.create().apply {
                        url = rel
                        name = title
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
        val (epHtml, xsrfToken, cookieHeader) = try {
            rawClient.newCall(GET(fullUrl, headers)).execute().use { resp ->
                if (!resp.isSuccessful) return@use Triple(null, null, null)
                val body = resp.body?.string()
                val setCookies = resp.headers("Set-Cookie")
                var xsrf: String? = null
                val cookiePairs = ArrayList<String>()
                for (sc in setCookies) {
                    val pair = sc.substringBefore(";").trim()
                    if (pair.isNotEmpty()) cookiePairs.add(pair)
                    if (pair.startsWith("XSRF-TOKEN=")) {
                        xsrf = runCatching {
                            URLDecoder.decode(pair.removePrefix("XSRF-TOKEN="), "UTF-8")
                        }.getOrNull()
                    }
                }
                Triple(body, xsrf, cookiePairs.joinToString("; "))
            }
        } catch (_: Throwable) {
            Triple(null, null, null)
        }

        if (epHtml == null) {
            return NovelChapter(
                chapter.name,
                listOf(NovelBlock.Paragraph("アルファポリスのエピソード取得に失敗しました。ネットワークを確認して再試行してください。", indent = false)),
            )
        }

        val doc = Jsoup.parse(epHtml, fullUrl)
        val pageTitle = doc.selectFirst("h2.episode-title, h1.title, h1")?.text()?.trim()
            ?.ifBlank { chapter.name } ?: chapter.name

        // Try direct #novelBody if server-side rendered
        val directBody = doc.getElementById("novelBody")
        if (directBody != null && directBody.text().isNotBlank()) {
            val blocks = parseHtmlContainerToBlocks(directBody, fullUrl, referer = fullUrl, keepRubyReading = keepRuby)
            if (blocks.isNotEmpty()) return NovelChapter(pageTitle, blocks)
        }

        // AlphaPolis loads episode text via POST /novel/episode_body with episode + token + X-XSRF-TOKEN
        val episodeId = BODY_EPISODE_REGEX.find(epHtml)?.groupValues?.get(1)
        val bodyToken = BODY_TOKEN_REGEX.find(epHtml)?.groupValues?.get(1)
        if (episodeId != null && bodyToken != null) {
            val formBody = FormBody.Builder()
                .add("episode", episodeId)
                .add("token", bodyToken)
                .build()
            val reqBuilder = Request.Builder()
                .url("$baseUrl/novel/episode_body")
                .headers(headers)
                .header("Referer", fullUrl)
                .header("Origin", baseUrl)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(formBody)
            if (!xsrfToken.isNullOrBlank()) {
                reqBuilder.header("X-XSRF-TOKEN", xsrfToken)
            }
            if (!cookieHeader.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookieHeader)
            }
            val bodyHtml = runCatching {
                rawClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) null else resp.body?.string()
                }
            }.getOrNull()

            if (!bodyHtml.isNullOrBlank() && !bodyHtml.trimStart().startsWith("{")) {
                val fragment = Jsoup.parseBodyFragment(bodyHtml, fullUrl).body()
                val blocks = parseHtmlContainerToBlocks(fragment, fullUrl, referer = fullUrl, keepRubyReading = keepRuby)
                if (blocks.isNotEmpty()) {
                    return NovelChapter(pageTitle, blocks)
                }
            }
        }

        val isRental = chapter.name.contains("[レンタル]") || epHtml.contains("レンタル")
        val notice = if (isRental) {
            "このエピソードはアルファポリスのレンタル（有料/待てば無料）対象です。WebView でログインしてから閲覧してください。"
        } else {
            "本文の取得に失敗しました。WebView で元ページを確認してください。"
        }
        return NovelChapter(pageTitle, listOf(NovelBlock.Paragraph(notice, indent = false)))
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("キーワード空欄時に下の並び替えと状態が有効になります"),
        SortFilter(),
        StatusFilter(),
    )

    private class SortFilter : Filter.Select<String>(
        "並び替え",
        arrayOf("アクセス順", "最新更新順", "お気に入り順", "新着順"),
    ) {
        private val keys = arrayOf("access", "content.last_episode_up_time", "favorite", "content.open_time")
        fun selectedValue(): String = keys.getOrElse(state) { "access" }
    }

    private class StatusFilter : Filter.Select<String>(
        "連載状態",
        arrayOf("すべて", "完結済", "連載中"),
    ) {
        private val keys = arrayOf("", "1", "0")
        fun selectedValue(): String = keys.getOrElse(state) { "" }
    }

    override fun setupExtraPreferences(screen: PreferenceScreen) {
        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_KEEP_RUBY
            title = "振假名（ルビ）を表示する"
            summary = "オンにすると漢字の後ろに (よみ) を括弧付きで表示します"
            setDefaultValue(false)
        }.let(screen::addPreference)
    }

    companion object {
        private const val PREF_KEEP_RUBY = "alphapolis_keep_ruby"
        private val NOVEL_PATH_REGEX = Regex("""/novel/(\d+)/(\d+)(?:\?.*)?$""")
        private val EPISODE_URL_REGEX = Regex("""/novel/\d+/\d+/episode/\d+""")
        private val EPISODES_JSON_REGEX = Regex(""""episodes"\s*:\s*(\[\{.*?\}\])""", RegexOption.DOT_MATCHES_ALL)
        private val BODY_EPISODE_REGEX = Regex("""['"]episode['"]\s*:\s*(\d+)""")
        private val BODY_TOKEN_REGEX = Regex("""['"]token['"]\s*:\s*['"]([a-f0-9]+)['"]""")
    }
}
