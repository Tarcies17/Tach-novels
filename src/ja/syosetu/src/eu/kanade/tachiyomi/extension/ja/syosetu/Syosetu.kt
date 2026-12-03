package eu.kanade.tachiyomi.extension.ja.syosetu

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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup

class Syosetu : BaseNovelHttpSource() {

    override val name = "小説家になろう"
    override val lang = "ja"
    override val baseUrl = "https://ncode.syosetu.com"
    override val supportsLatest = true

    private val json = Json { ignoreUnknownKeys = true }

    override fun headersBuilder(): Headers.Builder = Headers.Builder()
        .add("User-Agent", DESKTOP_UA)
        .add("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,application/json;q=0.8,*/*;q=0.7")
        .add("Accept-Language", "ja,zh-CN;q=0.8,en;q=0.5")
        .add("Cookie", "over18=yes")

    override fun popularMangaRequest(page: Int): Request {
        val st = (page - 1) * PAGE_SIZE + 1
        return GET("$API_URL?out=json&lim=$PAGE_SIZE&st=$st&order=hyoka", headers)
    }

    override fun popularMangaParse(response: Response): MangasPage =
        parseApiList(response)

    override fun latestUpdatesRequest(page: Int): Request {
        val st = (page - 1) * PAGE_SIZE + 1
        return GET("$API_URL?out=json&lim=$PAGE_SIZE&st=$st&order=new", headers)
    }

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseApiList(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val st = (page - 1) * PAGE_SIZE + 1
        var order = "hyoka"
        var genre = ""
        var type = ""

        filters.forEach { f ->
            when (f) {
                is OrderFilter -> order = f.selectedValue()
                is GenreFilter -> genre = f.selectedValue()
                is TypeFilter -> type = f.selectedValue()
                else -> Unit
            }
        }

        val url = StringBuilder("$API_URL?out=json&lim=$PAGE_SIZE&st=$st&order=$order")
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            // Direct ncode search (e.g. n2267be)
            if (NCODE_REGEX.matches(trimmed)) {
                url.append("&ncode=${trimmed.lowercase()}")
            } else {
                url.append("&word=${urlEncode(trimmed)}")
            }
        }
        if (genre.isNotEmpty()) url.append("&genre=$genre")
        if (type.isNotEmpty()) url.append("&type=$type")
        return GET(url.toString(), headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseApiList(response)

    private fun parseApiList(response: Response): MangasPage {
        val body = response.body?.string().orEmpty()
        val arr = json.parseToJsonElement(body).jsonArray
        if (arr.size <= 1) return MangasPage(emptyList(), false)

        val allCount = arr[0].jsonObject["allcount"]?.jsonPrimitive?.intOrNull ?: 0
        val currentStart = response.request.url.queryParameter("st")?.toIntOrNull() ?: 1
        val mangas = ArrayList<SManga>(arr.size - 1)

        for (i in 1 until arr.size) {
            val obj = arr[i].jsonObject
            val ncode = obj.str("ncode").lowercase()
            val title = obj.str("title")
            if (ncode.isEmpty() || title.isEmpty()) continue
            val writer = obj.str("writer")
            val genreName = genreLabel(obj["genre"]?.jsonPrimitive?.intOrNull ?: 0)
            val badge = if (genreName.isNotEmpty()) "小説家になろう · $genreName" else "小説家になろう"

            mangas.add(
                SManga.create().apply {
                    url = "/$ncode/"
                    this.title = title
                    author = writer
                    thumbnail_url = buildVirtualCoverUrl(title, writer, badge)
                    description = obj.str("story")
                    status = parseNarouStatus(obj)
                }
            )
        }

        // Narou API supports st up to 2000
        val hasNext = (currentStart + PAGE_SIZE - 1) < allCount && (currentStart + PAGE_SIZE) <= 2000
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request {
        val ncode = manga.url.trim('/').lowercase()
        return GET("$API_URL?out=json&ncode=$ncode", headers)
    }

    override fun mangaDetailsParse(response: Response): SManga {
        val body = response.body?.string().orEmpty()
        val arr = json.parseToJsonElement(body).jsonArray
        if (arr.size <= 1) return SManga.create()
        val obj = arr[1].jsonObject
        val title = obj.str("title")
        val writer = obj.str("writer")
        val genreName = genreLabel(obj["genre"]?.jsonPrimitive?.intOrNull ?: 0)
        val keywords = obj.str("keyword").split(Regex("\\s+")).filter { it.isNotBlank() }
        val allTags = (listOfNotNull(genreName.takeIf { it.isNotEmpty() }) + keywords).distinct()
        val epCount = obj["general_all_no"]?.jsonPrimitive?.intOrNull ?: 1
        val points = obj["global_point"]?.jsonPrimitive?.intOrNull ?: 0
        val updated = obj.str("general_lastup")
        val story = obj.str("story")
        val fullDesc = buildString {
            append(story)
            append("\n\n")
            append("・全 ${epCount} 話 / 総合評価 ${points} pt")
            if (updated.isNotEmpty()) append("\n・最終更新: $updated")
        }

        val badge = if (genreName.isNotEmpty()) "小説家になろう · $genreName" else "小説家になろう"
        return SManga.create().apply {
            this.title = title
            author = writer
            genre = allTags.joinToString(", ")
            description = fullDesc
            status = parseNarouStatus(obj)
            thumbnail_url = buildVirtualCoverUrl(title, writer, badge)
        }
    }

    override fun chapterListRequest(manga: SManga): Request {
        val ncode = manga.url.trim('/').lowercase()
        return GET("$baseUrl/$ncode/", headers)
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val firstUrl = response.request.url.toString()
        val ncode = firstUrl.substringAfter("ncode.syosetu.com/").substringBefore("/").lowercase()
        val firstHtml = response.body?.string().orEmpty()
        val firstDoc = Jsoup.parse(firstHtml, firstUrl)

        val chapters = ArrayList<SChapter>()
        var currentArc = ""

        fun parseTocPage(doc: org.jsoup.nodes.Document) {
            val eplist = doc.selectFirst(".p-eplist, .index_box") ?: return
            for (child in eplist.children()) {
                when {
                    child.hasClass("p-eplist__chapter-title") || child.hasClass("chapter_title") -> {
                        currentArc = child.text().trim()
                    }
                    child.hasClass("p-eplist__sublist") || child.hasClass("novel_sublist2") -> {
                        val a = child.selectFirst("a.p-eplist__subtitle, a") ?: continue
                        val href = a.attr("href").trim()
                        val subTitle = a.text().trim()
                        if (href.isEmpty() || subTitle.isEmpty()) continue
                        val fullName = if (currentArc.isNotEmpty()) "$currentArc · $subTitle" else subTitle
                        chapters.add(
                            SChapter.create().apply {
                                url = href
                                name = fullName
                            }
                        )
                    }
                }
            }
        }

        parseTocPage(firstDoc)

        // Follow TOC pagination (?p=2, ?p=3, ...) for long web novels (>100 chapters)
        var doc = firstDoc
        var guard = 0
        while (guard < MAX_TOC_PAGES) {
            val nextLink = doc.selectFirst("a.c-pager__item--next[href]") ?: break
            val nextHref = nextLink.attr("href").trim()
            if (nextHref.isEmpty()) break
            val nextUrl = resolveUrl(baseUrl, nextHref)
            val nextHtml = try {
                rawClient.newCall(GET(nextUrl, headers)).execute().use { resp ->
                    if (!resp.isSuccessful) null else resp.body?.string()
                }
            } catch (_: Throwable) {
                null
            } ?: break
            doc = Jsoup.parse(nextHtml, nextUrl)
            parseTocPage(doc)
            guard++
        }

        // Short story (短編): the ncode root page itself contains the body
        if (chapters.isEmpty()) {
            val hasBody = firstDoc.selectFirst(".p-novel__body, #novel_honbun") != null
            if (hasBody) {
                val title = firstDoc.selectFirst(".p-novel__title, .novel_title")?.text()?.trim() ?: "短編（本編）"
                chapters.add(
                    SChapter.create().apply {
                        url = "/$ncode/"
                        name = title
                        chapter_number = 1f
                    }
                )
                return chapters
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
            listOf(NovelBlock.Paragraph("エピソードの読み込みに失敗しました。ネットワークまたは WebView を確認してください。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val keepRuby = preferences.getString(PREF_RUBY, "paren") == "paren"
        val showNotes = preferences.getBoolean(PREF_NOTES, true)

        val pageTitle = doc.selectFirst("h1.p-novel__title, .novel_subtitle, .novel_title")
            ?.text()?.trim()?.ifBlank { chapter.name } ?: chapter.name

        val blocks = ArrayList<NovelBlock>()

        // Preface (前書き)
        if (showNotes) {
            val preface = doc.selectFirst(".p-novel__text--preface, #novel_p")
            if (preface != null) {
                val pBlocks = parseHtmlContainerToBlocks(preface, fullUrl, referer = fullUrl, keepRubyReading = keepRuby)
                if (pBlocks.isNotEmpty()) {
                    blocks.addAll(pBlocks)
                    blocks.add(NovelBlock.Separator)
                }
            }
        }

        // Main body (本文)
        val mainBody = doc.selectFirst(".p-novel__body .js-novel-text:not(.p-novel__text--preface):not(.p-novel__text--afterword)")
            ?: doc.selectFirst(".p-novel__text:not(.p-novel__text--preface):not(.p-novel__text--afterword)")
            ?: doc.selectFirst("#novel_honbun")
            ?: doc.selectFirst(".p-novel__body")

        if (mainBody != null) {
            blocks.addAll(parseHtmlContainerToBlocks(mainBody, fullUrl, referer = fullUrl, keepRubyReading = keepRuby))
        }

        // Afterword (後書き)
        if (showNotes) {
            val afterword = doc.selectFirst(".p-novel__text--afterword, #novel_a")
            if (afterword != null) {
                val aBlocks = parseHtmlContainerToBlocks(afterword, fullUrl, referer = fullUrl, keepRubyReading = keepRuby)
                if (aBlocks.isNotEmpty()) {
                    blocks.add(NovelBlock.Separator)
                    blocks.addAll(aBlocks)
                }
            }
        }

        if (blocks.isEmpty()) {
            blocks.add(NovelBlock.Paragraph("本文を取得できませんでした。", indent = false))
        }

        return NovelChapter(title = pageTitle, blocks = blocks)
    }

    private fun parseNarouStatus(obj: JsonObject): Int {
        val novelType = obj["noveltype"]?.jsonPrimitive?.intOrNull ?: 1
        val endFlag = obj["end"]?.jsonPrimitive?.intOrNull ?: 1
        return if (novelType == 2 || endFlag == 0) SManga.COMPLETED else SManga.ONGOING
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content?.takeUnless { it == "null" }?.trim().orEmpty()

    private fun genreLabel(code: Int): String = when (code) {
        101 -> "異世界〔恋愛〕"
        102 -> "現実世界〔恋愛〕"
        201 -> "ハイファンタジー"
        202 -> "ローファンタジー"
        301 -> "純文学"
        302 -> "ヒューマンドラマ"
        303 -> "歴史"
        304 -> "推理"
        305 -> "ホラー"
        306 -> "アクション"
        307 -> "コメディー"
        401 -> "VRゲーム"
        402 -> "宇宙"
        403 -> "空想科学"
        404 -> "パニック"
        9901 -> "童話"
        9902 -> "詩"
        9903 -> "エッセイ"
        9999 -> "その他"
        else -> ""
    }

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("キーワード・Nコード検索と併用可能"),
        OrderFilter(),
        GenreFilter(),
        TypeFilter(),
    )

    private class OrderFilter : Filter.Select<String>(
        "並び順",
        arrayOf("総合評価順", "週間ポイント順", "月間ポイント順", "ブックマーク数順", "新着更新順", "感想数順"),
    ) {
        private val keys = arrayOf("hyoka", "weeklypoint", "monthlypoint", "favnovelcnt", "new", "reviewcnt")
        fun selectedValue(): String = keys.getOrElse(state) { "hyoka" }
    }

    private class GenreFilter : Filter.Select<String>(
        "ジャンル",
        arrayOf(
            "すべて",
            "異世界〔恋愛〕",
            "現実世界〔恋愛〕",
            "ハイファンタジー",
            "ローファンタジー",
            "純文学",
            "ヒューマンドラマ",
            "歴史",
            "推理",
            "ホラー",
            "アクション",
            "コメディー",
            "VRゲーム",
            "宇宙",
            "空想科学",
            "パニック",
        ),
    ) {
        private val keys = arrayOf("", "101", "102", "201", "202", "301", "302", "303", "304", "305", "306", "307", "401", "402", "403", "404")
        fun selectedValue(): String = keys.getOrElse(state) { "" }
    }

    private class TypeFilter : Filter.Select<String>(
        "作品タイプ",
        arrayOf("すべて", "連載中", "完結済", "短編"),
    ) {
        private val keys = arrayOf("", "r", "er", "t")
        fun selectedValue(): String = keys.getOrElse(state) { "" }
    }

    override fun setupExtraPreferences(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_RUBY
            title = "振り仮名（ルビ）表示"
            entries = arrayOf("括弧付き表示：漢字(かんじ)", "漢字のみ表示（スッキリ排版）")
            entryValues = arrayOf("paren", "hide")
            setDefaultValue("paren")
            summary = "%s"
        }.let(screen::addPreference)

        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_NOTES
            title = "作者の前書き・後書きを表示"
            setDefaultValue(true)
        }.let(screen::addPreference)
    }

    companion object {
        private const val API_URL = "https://api.syosetu.com/novelapi/api/"
        private const val PAGE_SIZE = 25
        private const val MAX_TOC_PAGES = 30
        private const val PREF_RUBY = "syosetu_ruby"
        private const val PREF_NOTES = "syosetu_notes"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        private val NCODE_REGEX = Regex("^[nN]\\d{4}[a-zA-Z]{1,2}$")
    }
}
