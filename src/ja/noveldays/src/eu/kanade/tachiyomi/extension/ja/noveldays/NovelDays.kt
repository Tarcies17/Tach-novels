package eu.kanade.tachiyomi.extension.ja.noveldays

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
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup

class NovelDays : BaseNovelHttpSource() {

    override val name = "NOVEL DAYS"
    override val lang = "ja"
    override val baseUrl = "https://novel.daysneo.com"
    override val supportsLatest = true

    private val keepRuby: Boolean
        get() = preferences.getBoolean(PREF_KEEP_RUBY, false)

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .set("Accept-Language", "ja,zh-CN;q=0.8,en;q=0.5")
        .set("Referer", "$baseUrl/")

    override fun popularMangaRequest(page: Int): Request =
        GET("$baseUrl/ranking/?works_type[]=2&mode=all&page_num=$page", headers)

    override fun popularMangaParse(response: Response): MangasPage =
        parseWorkList(response)

    override fun latestUpdatesRequest(page: Int): Request =
        GET("$baseUrl/ranking/?works_type[]=2&mode=3days&page_num=$page", headers)

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseWorkList(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val sb = StringBuilder("$baseUrl/ranking/?works_type[]=2&page_num=$page")
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            sb.append("&free_word=${urlEncode(trimmed)}")
        }

        filters.forEach { f ->
            when (f) {
                is ModeFilter -> sb.append("&mode=${f.selectedValue()}")
                is GenreFilter -> {
                    val g = f.selectedValue()
                    if (g.isNotEmpty()) sb.append("&genre_id[]=$g")
                }
                is StatusFilter -> {
                    val st = f.selectedValue()
                    if (st.isNotEmpty()) sb.append("&status[]=$st")
                }
                else -> Unit
            }
        }
        return GET(sb.toString(), headers)
    }

    override fun searchMangaParse(response: Response): MangasPage =
        parseWorkList(response)

    private fun parseWorkList(response: Response): MangasPage {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val mangas = ArrayList<SManga>()
        val seen = HashSet<String>()

        for (li in doc.select("ul.tile > li")) {
            val link = li.selectFirst("li.title a[href*=/works/], a[href*=/works/]") ?: continue
            val m = WORK_URL_REGEX.find(link.attr("href")) ?: continue
            val relUrl = "/works/${m.groupValues[1]}.html"
            if (!seen.add(relUrl)) continue

            val title = li.selectFirst("li.title a")?.text()?.trim()?.ifBlank { link.text().trim() }
                ?: link.text().trim()
            if (title.isEmpty()) continue

            val cover = li.selectFirst("img")?.let { extractImageUrl(it, finalUrl) }
                ?: buildVirtualCoverUrl(title, "", "NOVEL DAYS")
            val author = li.selectFirst("a[href*=/author/]")?.text()?.trim()

            mangas.add(
                SManga.create().apply {
                    url = relUrl
                    this.title = title
                    this.author = author
                    thumbnail_url = cover
                }
            )
        }

        val hasNext = doc.selectFirst("a[href*=page_num=]:contains(次), .pager a.next") != null || mangas.size >= 40
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun mangaDetailsParse(response: Response): SManga {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val title = doc.selectFirst(".detail3 strong, h2, title")?.text()?.trim()
            ?.substringBefore(" - NOVEL DAYS")?.trim().orEmpty()
        val author = doc.selectFirst(".detail3 a[href*=/author/], a[href*=/author/]")?.text()?.trim()
        val cover = doc.selectFirst("img[src*=img-novel.daysneo.com/work/]")?.let { extractImageUrl(it, finalUrl) }
            ?: buildVirtualCoverUrl(title, author.orEmpty(), "NOVEL DAYS")

        var status = SManga.UNKNOWN
        val genres = ArrayList<String>()
        for (dl in doc.select("dl.dl03")) {
            val dt = dl.selectFirst("dt")?.text()?.trim().orEmpty()
            val dd = dl.selectFirst("dd")?.text()?.trim().orEmpty()
            when {
                dt.contains("執筆状況") -> status = when {
                    dd.contains("完結") -> SManga.COMPLETED
                    dd.contains("連載") -> SManga.ONGOING
                    else -> SManga.UNKNOWN
                }
                dt.contains("ジャンル") && dd.isNotEmpty() -> genres.add(dd)
            }
        }
        doc.select(".tag a").map { it.text().trim() }.filter { it.isNotEmpty() }.forEach { genres.add(it) }

        val desc = doc.selectFirst("meta[name=description]")?.attr("content")?.trim().orEmpty()

        return SManga.create().apply {
            this.title = title
            this.author = author
            this.thumbnail_url = cover
            this.genre = genres.distinct().joinToString(", ")
            this.description = desc
            this.status = status
        }
    }

    override fun chapterListRequest(manga: SManga): Request =
        GET(resolveUrl(baseUrl, manga.url), headers)

    override fun chapterListParse(response: Response): List<SChapter> {
        val finalUrl = response.request.url.toString()
        val doc = Jsoup.parse(response.body?.string().orEmpty(), finalUrl)

        val chapters = ArrayList<SChapter>()
        val seen = HashSet<String>()

        for (a in doc.select("a[href*=/works/episode/]")) {
            val href = a.attr("href").trim()
            val m = EPISODE_URL_REGEX.find(href) ?: continue
            val relUrl = "/works/episode/${m.groupValues[1]}.html"
            val label = a.selectFirst("span")?.text()?.trim()?.ifBlank { a.text().trim() }
                ?: a.text().trim()
            if (label.isEmpty() || label.contains("1話目から読む")) continue
            if (!seen.add(relUrl)) continue
            chapters.add(
                SChapter.create().apply {
                    url = relUrl
                    name = label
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
            listOf(NovelBlock.Paragraph("NOVEL DAYS のエピソード取得に失敗しました。ネットワークを確認して再試行してください。", indent = false)),
        )

        val doc = Jsoup.parse(html, fullUrl)
        val pageTitle = doc.selectFirst("div.episode h1, h1")?.text()?.trim()
            ?.ifBlank { chapter.name } ?: chapter.name

        val bodyEl = doc.selectFirst("div.episode div.inner") ?: doc.selectFirst("div.episode")
        val blocks = if (bodyEl != null) {
            bodyEl.select("p.moji-count, h1, script, style").remove()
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

    override fun getFilterList(): FilterList = FilterList(
        ModeFilter(),
        GenreFilter(),
        StatusFilter(),
    )

    private class ModeFilter : Filter.Select<String>(
        "期間",
        arrayOf("累計", "3日間"),
    ) {
        private val keys = arrayOf("all", "3days")
        fun selectedValue(): String = keys.getOrElse(state) { "all" }
    }

    private class GenreFilter : Filter.Select<String>(
        "ジャンル",
        arrayOf(
            "すべて", "ファンタジー", "恋愛・ラブコメ", "ミステリー", "学園・青春",
            "現代アクション", "ホラー", "現代ドラマ・社会派", "歴史", "SF",
        ),
    ) {
        private val keys = arrayOf("", "1", "2", "7", "3", "5", "6", "4", "8", "9")
        fun selectedValue(): String = keys.getOrElse(state) { "" }
    }

    private class StatusFilter : Filter.Select<String>(
        "公開状態",
        arrayOf("すべて", "連載中", "完結"),
    ) {
        private val keys = arrayOf("", "0", "2")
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
        private const val PREF_KEEP_RUBY = "noveldays_keep_ruby"
        private val WORK_URL_REGEX = Regex("""/works/([a-f0-9]+)\.html""")
        private val EPISODE_URL_REGEX = Regex("""/works/episode/([a-f0-9]+)\.html""")
    }
}
