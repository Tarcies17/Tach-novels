package eu.kanade.tachiyomi.extension.ja.kakuyomu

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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup

class Kakuyomu : BaseNovelHttpSource() {

    override val name = "カクヨム"
    override val lang = "ja"
    override val baseUrl = "https://kakuyomu.jp"
    override val supportsLatest = true

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val keepRuby: Boolean
        get() = preferences.getBoolean(PREF_KEEP_RUBY, false)

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .set("Accept-Language", "ja,zh-CN;q=0.8,en;q=0.5")
        .set("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/rankings/all/weekly?work_variation=long", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseApolloWorkList(response, hasPagination = false)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/search?q=&order=last_episode_published_at&page=$page", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseApolloWorkList(response, hasPagination = true)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        var genre = ""
        var period = "weekly"
        var order = "weekly_ranking"
        var status = ""

        filters.forEach { f ->
            when (f) {
                is GenreFilter -> genre = f.selectedValue()
                is PeriodFilter -> period = f.selectedValue()
                is OrderFilter -> order = f.selectedValue()
                is StatusFilter -> status = f.selectedValue()
                else -> Unit
            }
        }

        if (trimmed.isNotEmpty()) {
            val sb = StringBuilder("$baseUrl/search?q=${urlEncode(trimmed)}&order=$order&page=$page")
            if (genre.isNotEmpty() && genre != "all") sb.append("&genre_name=$genre")
            if (status.isNotEmpty()) sb.append("&serial_status=$status")
            return GET(sb.toString(), headers)
        }

        if (genre.isNotEmpty()) {
            return GET("$baseUrl/rankings/$genre/$period?work_variation=long", headers)
        }

        val sb = StringBuilder("$baseUrl/search?q=&order=$order&page=$page")
        if (status.isNotEmpty()) sb.append("&serial_status=$status")
        return GET(sb.toString(), headers)
    }

    override fun searchMangaParse(response: Response): MangasPage {
        val url = response.request.url.toString()
        return parseApolloWorkList(response, hasPagination = url.contains("/search"))
    }

    private fun parseApolloWorkList(response: Response, hasPagination: Boolean): MangasPage {
        val html = response.body?.string().orEmpty()
        val apollo = extractApolloState(html) ?: return MangasPage(emptyList(), false)

        val orderedIds = LinkedHashSet<String>()
        val rootQuery = apollo["ROOT_QUERY"]?.jsonObject
        if (rootQuery != null) {
            for ((k, v) in rootQuery) {
                if (k.startsWith("rankedWorks") || k.startsWith("searchWorks")) {
                    val nodes = runCatching {
                        val obj = v.jsonObject
                        obj["nodes"]?.jsonArray ?: obj["edges"]?.jsonArray
                    }.getOrNull() ?: continue
                    for (node in nodes) {
                        val ref = runCatching {
                            val nObj = node.jsonObject
                            nObj["__ref"]?.jsonPrimitive?.contentOrNull
                                ?: nObj["work"]?.jsonObject?.get("__ref")?.jsonPrimitive?.contentOrNull
                                ?: nObj["node"]?.jsonObject?.get("__ref")?.jsonPrimitive?.contentOrNull
                        }.getOrNull() ?: continue
                        if (ref.startsWith("Work:")) orderedIds.add(ref)
                    }
                }
            }
        }

        if (orderedIds.isEmpty()) {
            for (k in apollo.keys) {
                if (k.startsWith("Work:")) orderedIds.add(k)
            }
        }

        val mangas = ArrayList<SManga>(orderedIds.size)
        for (ref in orderedIds) {
            val work = apollo[ref]?.jsonObject ?: continue
            val id = work["id"]?.jsonPrimitive?.contentOrNull ?: continue
            val title = work["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (title.isEmpty()) continue
            val author = resolveAuthorName(apollo, work)
            val genre = work["genre"]?.jsonPrimitive?.contentOrNull?.let { translateGenre(it) }
            val intro = work["introduction"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val statusStr = work["serialStatus"]?.jsonPrimitive?.contentOrNull.orEmpty()

            mangas.add(
                SManga.create().apply {
                    url = "/works/$id"
                    this.title = title
                    this.author = author
                    this.genre = genre
                    this.description = intro
                    this.status = when (statusStr) {
                        "COMPLETED" -> SManga.COMPLETED
                        "RUNNING" -> SManga.ONGOING
                        else -> SManga.UNKNOWN
                    }
                    thumbnail_url = buildVirtualCoverUrl(title, author.orEmpty(), "カクヨム")
                }
            )
        }

        val hasNext = hasPagination && mangas.size >= 18
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val html = response.body?.string().orEmpty()
        val apollo = extractApolloState(html)
        val wid = WORK_ID_REGEX.find(response.request.url.toString())?.groupValues?.get(1)
        val work = if (apollo != null && wid != null) apollo["Work:$wid"]?.jsonObject else null

        if (work != null && apollo != null) {
            val title = work["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val author = resolveAuthorName(apollo, work).orEmpty()
            val genre = work["genre"]?.jsonPrimitive?.contentOrNull?.let { translateGenre(it) }
            val tags = work["tagLabels"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            val allGenres = (listOfNotNull(genre) + tags).distinct().joinToString(", ")
            val catchphrase = work["catchphrase"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val intro = work["introduction"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val desc = listOf(catchphrase, intro).filter { it.isNotEmpty() }.joinToString("\n\n")
            val statusStr = work["serialStatus"]?.jsonPrimitive?.contentOrNull.orEmpty()

            return SManga.create().apply {
                this.title = title
                this.author = author.ifEmpty { null }
                this.genre = allGenres
                this.description = desc
                this.status = when (statusStr) {
                    "COMPLETED" -> SManga.COMPLETED
                    "RUNNING" -> SManga.ONGOING
                    else -> SManga.UNKNOWN
                }
                thumbnail_url = buildVirtualCoverUrl(title, author, "カクヨム")
            }
        }

        val doc = Jsoup.parse(html, response.request.url.toString())
        val title = doc.selectFirst("h1")?.text()?.trim().orEmpty()
        return SManga.create().apply {
            this.title = title
            this.description = doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
            thumbnail_url = buildVirtualCoverUrl(title, "", "カクヨム")
        }
    }

    override fun chapterListRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val html = response.body?.string().orEmpty()
        val wid = WORK_ID_REGEX.find(finalUrl)?.groupValues?.get(1) ?: return emptyList()
        val apollo = extractApolloState(html)

        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()

        if (apollo != null) {
            val work = apollo["Work:$wid"]?.jsonObject
            val tocRefs = work?.get("tableOfContentsV2")?.jsonArray
                ?.mapNotNull { it.jsonObject["__ref"]?.jsonPrimitive?.contentOrNull }
                .orEmpty()

            for (tocRef in tocRefs) {
                val toc = apollo[tocRef]?.jsonObject ?: continue
                val chapterRef = toc["chapter"]?.jsonObject?.get("__ref")?.jsonPrimitive?.contentOrNull
                val chapterTitle = if (chapterRef != null) {
                    apollo[chapterRef]?.jsonObject?.get("title")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                } else ""

                val epRefs = toc["episodeUnions"]?.jsonArray
                    ?.mapNotNull { it.jsonObject["__ref"]?.jsonPrimitive?.contentOrNull }
                    .orEmpty()
                for (epRef in epRefs) {
                    val ep = apollo[epRef]?.jsonObject ?: continue
                    val eid = ep["id"]?.jsonPrimitive?.contentOrNull ?: continue
                    val epTitle = ep["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val epUrl = "/works/$wid/episodes/$eid"
                    if (!seen.add(epUrl) || epTitle.isEmpty()) continue
                    chapters.add(
                        SChapter.create().apply {
                            url = epUrl
                            name = if (chapterTitle.isNotEmpty()) "$chapterTitle · $epTitle" else epTitle
                        }
                    )
                }
            }
        }

        // Fallback to HTML anchors if Apollo layout changes
        if (chapters.isEmpty()) {
            val doc = Jsoup.parse(html, finalUrl)
            for (a in doc.select("a[href*=/works/$wid/episodes/]")) {
                val href = a.attr("href").trim().substringBefore("?")
                val rel = if (href.startsWith("http")) "/" + href.substringAfter("://").substringAfter("/") else href
                if (!seen.add(rel)) continue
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
        val html = try {
            rawClient.newCall(GET(fullUrl, headers)).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        } catch (_: Throwable) {
            null
        } ?: return NovelChapter(
            chapter.name,
            listOf(NovelBlock.Paragraph("カクヨムのエピソード取得に失敗しました。ネットワークを確認して再試行してください。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.selectFirst("p.widget-episodeTitle, h1")?.text()?.trim()
            ?.ifBlank { chapter.name } ?: chapter.name

        val bodyEl = doc.selectFirst("div.widget-episodeBody")
        val blocks = if (bodyEl != null) {
            parseHtmlContainerToBlocks(bodyEl, fullUrl, referer = fullUrl, keepRubyReading = keepRuby)
        } else {
            emptyList()
        }

        if (blocks.isEmpty()) {
            return NovelChapter(
                pageTitle,
                listOf(NovelBlock.Paragraph("本文を取得できませんでした。WebView で元ページを確認してください。", indent = false)),
            )
        }
        return NovelChapter(title = pageTitle, blocks = blocks)
    }

    private fun extractApolloState(html: String): JsonObject? {
        val doc = Jsoup.parse(html)
        val nextData = doc.getElementById("next-data")?.data()
            ?: doc.getElementById("__NEXT_DATA__")?.data()
            ?: return null
        return runCatching {
            val root = json.parseToJsonElement(nextData).jsonObject
            root["props"]?.jsonObject?.get("pageProps")?.jsonObject?.get("__APOLLO_STATE__")?.jsonObject
        }.getOrNull()
    }

    private fun resolveAuthorName(apollo: JsonObject, work: JsonObject): String? {
        val alt = work["alternateAuthorName"]?.jsonPrimitive?.contentOrNull?.trim()
        if (!alt.isNullOrEmpty()) return alt
        val ref = work["author"]?.jsonObject?.get("__ref")?.jsonPrimitive?.contentOrNull ?: return null
        val user = apollo[ref]?.jsonObject ?: return null
        return user["activityName"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: user["name"]?.jsonPrimitive?.contentOrNull?.trim()
    }

    private fun translateGenre(key: String): String = when (key) {
        "FANTASY" -> "異世界ファンタジー"
        "ACTION" -> "現代ファンタジー"
        "SF" -> "SF"
        "LOVE_STORY" -> "恋愛"
        "ROMANCE" -> "ラブコメ"
        "DRAMA" -> "現代ドラマ"
        "HORROR" -> "ホラー"
        "MYSTERY" -> "ミステリー"
        "NONFICTION" -> "エッセイ・ノンフィクション"
        "HISTORY" -> "歴史・時代・伝奇"
        "CRITICISM" -> "創作論・評論"
        "POETRY" -> "詩・童話・その他"
        else -> key
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("キーワード空欄時はジャンル別ランキングまたは検索順が適用されます"),
        GenreFilter(),
        PeriodFilter(),
        OrderFilter(),
        StatusFilter(),
    )

    private class GenreFilter : Filter.Select<String>(
        "ジャンル (ランキング)",
        arrayOf("総合 (すべて)", "異世界ファンタジー", "現代ファンタジー", "SF", "恋愛", "ラブコメ", "現代ドラマ", "ホラー", "ミステリー", "歴史・時代・伝奇"),
    ) {
        private val keys = arrayOf("", "fantasy", "action", "sf", "love_story", "romance", "drama", "horror", "mystery", "history")
        fun selectedValue(): String = keys.getOrElse(state) { "" }
    }

    private class PeriodFilter : Filter.Select<String>(
        "ランキング期間",
        arrayOf("週間", "日間", "月間", "年間", "累計"),
    ) {
        private val keys = arrayOf("weekly", "daily", "monthly", "yearly", "entire")
        fun selectedValue(): String = keys.getOrElse(state) { "weekly" }
    }

    private class OrderFilter : Filter.Select<String>(
        "検索並び替え",
        arrayOf("週間ランキング", "累計ランキング", "最新更新順", "人気順"),
    ) {
        private val keys = arrayOf("weekly_ranking", "entire_ranking", "last_episode_published_at", "popular")
        fun selectedValue(): String = keys.getOrElse(state) { "weekly_ranking" }
    }

    private class StatusFilter : Filter.Select<String>(
        "連載状態 (検索)",
        arrayOf("すべて", "連載中", "完結済"),
    ) {
        private val keys = arrayOf("", "running", "completed")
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
        private const val PREF_KEEP_RUBY = "kakuyomu_keep_ruby"
        private val WORK_ID_REGEX = Regex("""/works/(\d+)""")
    }
}
