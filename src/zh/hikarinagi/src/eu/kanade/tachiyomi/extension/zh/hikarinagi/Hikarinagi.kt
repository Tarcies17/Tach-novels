package eu.kanade.tachiyomi.extension.zh.hikarinagi

import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.lib.novelrenderer.EpubParser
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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Hikarinagi (www.hikarinagi.org) Light Novel source for Tachimanga.
 *
 * Uses Hikarinagi's public v3 BFF APIs for catalog/ranking/search/metadata, and
 * Hikarinagi's authenticated EPUB download pipeline (using the user's own logged-in
 * Tachimanga WebView session cookies, with persistent local volume EPUB caching so
 * turning pages or reopening never re-consumes download quota).
 */
class Hikarinagi : BaseNovelHttpSource() {

    override val name = "Hikarinagi 光凪轻小说"
    override val lang = "zh"
    override val baseUrl = "https://www.hikarinagi.org"
    override val supportsLatest = true

    private val json = Json { ignoreUnknownKeys = true }
    private val secureRandom by lazy { SecureRandom() }

    private val epubCacheDir: File by lazy {
        val dir = File(fontCacheDir.parentFile ?: fontCacheDir, "hikarinagi_epub_cache")
        dir.apply { runCatching { mkdirs() } }
    }

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "application/json, text/plain, */*")
        .set("Accept-Language", "zh-CN,zh;q=0.9")
        .set("Referer", "$baseUrl/light-novels")
        .set("Origin", baseUrl)

    override fun popularMangaRequest(page: Int): Request {
        val readableParam = if (onlyReadableDefault) "&readable=true" else ""
        return GET(
            "$baseUrl/api/pages/light-novels/browse?page=$page&sort=read_times:desc$readableParam",
            headers,
        )
    }

    override fun popularMangaParse(response: Response): MangasPage =
        parseBrowseResponse(response)

    override fun latestUpdatesRequest(page: Int): Request {
        val readableParam = if (onlyReadableDefault) "&readable=true" else ""
        return GET(
            "$baseUrl/api/pages/light-novels/browse?page=$page&sort=revised_at:desc$readableParam",
            headers,
        )
    }

    override fun latestUpdatesParse(response: Response): MangasPage =
        parseBrowseResponse(response)

    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            return GET("$baseUrl/api/v3/search/instant?q=${urlEncode(trimmed)}", headers)
        }

        var sortValue = "read_times:desc"
        var readableOnly = onlyReadableDefault
        var pubStatus = ""

        filters.forEach { f ->
            when (f) {
                is SortFilter -> sortValue = f.selectedValue()
                is ReadableFilter -> readableOnly = f.state
                is StatusFilter -> pubStatus = f.selectedValue()
                else -> Unit
            }
        }

        val url = StringBuilder("$baseUrl/api/pages/light-novels/browse?page=$page&sort=$sortValue")
        if (readableOnly) url.append("&readable=true")
        if (pubStatus.isNotEmpty()) url.append("&status=$pubStatus")
        return GET(url.toString(), headers)
    }

    override fun searchMangaParse(response: Response): MangasPage {
        val reqPath = response.request.url.encodedPath
        if (reqPath.contains("/search/instant")) {
            return parseInstantSearchResponse(response)
        }
        return parseBrowseResponse(response)
    }

    private fun parseInstantSearchResponse(response: Response): MangasPage {
        val root = json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
        val data = root["data"]?.jsonObject ?: return MangasPage(emptyList(), false)
        val groups = data["groups"]?.jsonArray ?: return MangasPage(emptyList(), false)

        val mangas = ArrayList<SManga>()
        for (groupEl in groups) {
            val g = groupEl.jsonObject
            if (g.str("type") != "light_novel") continue
            val items = g["items"]?.jsonArray ?: continue
            for (itemEl in items) {
                val item = itemEl.jsonObject
                val id = item["id"]?.jsonPrimitive?.intOrNull ?: continue
                val title = item.str("title").ifBlank { item.str("name_cn") }.ifBlank { item.str("name") }
                if (title.isEmpty()) continue
                val coverSrc = item["cover"]?.jsonObject?.str("src")
                mangas.add(
                    SManga.create().apply {
                        url = "/light-novels/$id"
                        this.title = title
                        thumbnail_url = buildImageUrl(coverSrc)
                    }
                )
            }
        }
        return MangasPage(mangas, false)
    }

    private fun parseBrowseResponse(response: Response): MangasPage {
        val root = json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
        val listObj = root["list"]?.jsonObject ?: root["data"]?.jsonObject ?: root
        val items: JsonArray = listObj["items"]?.jsonArray
            ?: listObj["data"]?.jsonArray
            ?: root["ranking"]?.jsonObject?.get("items")?.jsonArray
            ?: return MangasPage(emptyList(), false)

        val mangas = ArrayList<SManga>(items.size)
        for (el in items) {
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.intOrNull ?: continue
            val title = obj.str("name_cn").ifBlank { obj.str("name") }
            if (title.isEmpty()) continue

            val coverSrc = extractFirstCoverSrc(obj)
            val authorName = obj["author"]?.jsonObject?.str("name")
            val bunkoName = obj["bunko"]?.jsonObject?.str("name")

            mangas.add(
                SManga.create().apply {
                    url = "/light-novels/$id"
                    this.title = title
                    author = authorName
                    thumbnail_url = buildImageUrl(coverSrc)
                        ?: buildVirtualCoverUrl(title, authorName.orEmpty(), bunkoName?.ifBlank { "Hikarinagi" } ?: "Hikarinagi")
                    status = parseNovelStatus(obj.str("novel_status"))
                }
            )
        }

        val currentPage = response.request.url.queryParameter("page")?.toIntOrNull() ?: 1
        val metaObj = listObj["meta"]?.jsonObject ?: listObj["pagination"]?.jsonObject
        val totalPages = metaObj?.get("total_pages")?.jsonPrimitive?.intOrNull
            ?: metaObj?.get("totalPages")?.jsonPrimitive?.intOrNull
            ?: listObj["total_pages"]?.jsonPrimitive?.intOrNull
        val hasNext = if (totalPages != null) currentPage < totalPages else mangas.size >= 40
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request {
        val id = extractId(manga.url)
        return GET("$baseUrl/api/pages/light-novels/$id", headers)
    }

    override fun mangaDetailsParse(response: Response): SManga {
        val root = json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
        val novel = root["light_novel"]?.jsonObject ?: return SManga.create()
        val titleCn = novel.str("name_cn")
        val titleJp = novel.str("name")
        val displayTitle = titleCn.ifBlank { titleJp }

        val coverSrc = extractFirstCoverSrc(novel)

        var authorName: String? = novel["author"]?.jsonObject?.str("name")?.takeIf { it.isNotEmpty() }
        var artistName: String? = null
        root["people"]?.jsonArray?.forEach { pe ->
            val p = pe.jsonObject
            val role = (p.str("code").ifBlank { p.str("relation") }.ifBlank { p.str("role") }).uppercase()
            val personObj = p["person"]?.jsonObject
            val pName = personObj?.str("trans_name")?.takeIf { it.isNotEmpty() }
                ?: personObj?.str("name")?.takeIf { it.isNotEmpty() }
                ?: p.str("name")
            if (pName.isNotEmpty()) {
                if (role.contains("AUTHOR") || role.contains("WRITER")) {
                    if (authorName.isNullOrBlank()) authorName = pName
                } else if (role.contains("ILLUSTRAT") || role.contains("ART")) {
                    if (artistName.isNullOrBlank()) artistName = pName
                }
            }
        }

        val tags = root["tags"]?.jsonArray?.mapNotNull { te ->
            val to = te.jsonObject
            to["tag"]?.jsonObject?.str("name")?.takeIf { it.isNotEmpty() }
                ?: to.str("name").takeIf { it.isNotEmpty() }
        }?.distinct().orEmpty()

        val summary = novel.str("summary_cn").ifBlank { novel.str("summary") }.ifBlank { novel.str("description") }
        val bunko = novel["bunko"]?.jsonObject?.str("name")
        val rating = root["rate_stats"]?.jsonObject?.get("average")?.jsonPrimitive?.doubleOrNull

        val desc = buildString {
            if (titleJp.isNotEmpty() && titleJp != displayTitle) {
                append("原名：").append(titleJp).append("\n")
            }
            if (!bunko.isNullOrBlank()) {
                append("文库：").append(bunko).append("\n")
            }
            if (rating != null && rating > 0.0) {
                append("Hikarinagi 评分：").append(String.format("%.1f", rating)).append("\n")
            }
            if (isNotEmpty() && summary.isNotEmpty()) append("\n")
            append(summary)
        }

        return SManga.create().apply {
            title = displayTitle
            author = authorName
            artist = artistName
            genre = tags.joinToString(", ")
            status = parseNovelStatus(novel.str("novel_status"))
            description = desc.trim()
            thumbnail_url = buildImageUrl(coverSrc)
                ?: buildVirtualCoverUrl(displayTitle, authorName.orEmpty(), bunko?.ifBlank { "Hikarinagi" } ?: "Hikarinagi")
        }
    }

    override fun chapterListRequest(manga: SManga): Request {
        val id = extractId(manga.url)
        return GET("$baseUrl/api/pages/light-novels/$id", headers)
    }

    override fun chapterListParse(response: Response): List<SChapter> {
        val root = json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
        val novel = root["light_novel"]?.jsonObject ?: return emptyList()
        val seriesId = novel["id"]?.jsonPrimitive?.intOrNull ?: return emptyList()

        // Prefer volumes from sets (preserves edition grouping), fallback to flat volumes[]
        val volumePairs = ArrayList<Pair<String, JsonObject>>()
        val seenVolIds = HashSet<Int>()

        root["sets"]?.jsonArray?.forEach { setEl ->
            val setObj = setEl.jsonObject
            val setName = setObj.str("name")
            setObj["volumes"]?.jsonArray?.forEach { vEl ->
                val v = vEl.jsonObject
                val vid = v["id"]?.jsonPrimitive?.intOrNull ?: return@forEach
                if (seenVolIds.add(vid)) {
                    volumePairs.add(setName to v)
                }
            }
        }
        root["volumes"]?.jsonArray?.forEach { vEl ->
            val v = vEl.jsonObject
            val vid = v["id"]?.jsonPrimitive?.intOrNull ?: return@forEach
            if (seenVolIds.add(vid)) {
                volumePairs.add("" to v)
            }
        }

        val chapters = ArrayList<SChapter>()
        for ((setName, vol) in volumePairs) {
            val volId = vol["id"]?.jsonPrimitive?.intOrNull ?: continue
            val label = vol.str("volume_label").ifBlank { vol["volume_number"]?.jsonPrimitive?.content.orEmpty() }
            val volName = vol.str("name_cn").ifBlank { vol.str("name") }
            val readable = vol["readable"]?.jsonPrimitive?.booleanOrNull ?: true
            val prefix = buildString {
                if (setName.isNotEmpty() && volumePairs.any { it.first != setName }) {
                    append("[$setName] ")
                }
                if (label.isNotEmpty()) append("第${label}卷 ")
            }
            val suffix = if (!readable) " (暂无资源)" else ""
            val display = "$prefix$volName$suffix".trim()

            chapters.add(
                SChapter.create().apply {
                    url = "/light-novel-volumes/$volId/read?seriesId=$seriesId&volId=$volId"
                    name = display
                    chapter_number = vol["volume_number"]?.jsonPrimitive?.content?.toFloatOrNull()
                        ?: (chapters.size + 1).toFloat()
                }
            )
        }

        // Tachiyomi convention: newest volume at top
        chapters.reverse()
        return chapters
    }

    override fun loadNovelChapter(chapter: SChapter): NovelChapter {
        val params = parseQueryParams(chapter.url)
        val seriesId = params["seriesId"]?.toIntOrNull()
        val volId = params["volId"]?.toIntOrNull()
            ?: VOLUME_ID_REGEX.find(chapter.url)?.groupValues?.get(1)?.toIntOrNull()

        if (seriesId == null || volId == null) {
            return noticeChapter(chapter.name, listOf("无法解析分卷 ID，请刷新章节列表后重试。"))
        }

        // 1. Check persistent local EPUB cache first (zero redundant download / quota usage!)
        val cachedEpub = File(epubCacheDir, "vol_${volId}.epub")
        if (cachedEpub.exists() && cachedEpub.length() > 512L) {
            val parsed = runCatching { EpubParser.parse(cachedEpub.readBytes(), chapter.name) }.getOrNull()
            if (parsed != null && parsed.blocks.isNotEmpty()) {
                return parsed
            }
            runCatching { cachedEpub.delete() }
        }

        // 2. Request download quote via Hikarinagi official authenticated API (uses WebView session cookies)
        val quoteBody = """{"kind":"NOVEL","series_id":$seriesId,"format":"EPUB","item_ids":[$volId]}"""
        val quoteResp = postJson("$baseUrl/api/v3/user/me/downloads/quotes", quoteBody)
            ?: return noticeChapter(
                chapter.name,
                listOf("网络请求失败，无法连接到 Hikarinagi 服务器，请检查网络或代理设置后重试。"),
            )

        if (quoteResp.first == 401 || quoteResp.first == 403) {
            return noticeChapter(
                "需要登录 Hikarinagi 账号",
                listOf(
                    "Hikarinagi 在线阅读与分卷获取需要验证您的个人账号登录状态。",
                    "操作步骤：",
                    "1. 点击 Tachimanga 右上角的「浏览器 / WebView」图标打开 www.hikarinagi.org；",
                    "2. 在内置网页中登录您的 Hikarinagi 账号；",
                    "3. 返回 Tachimanga 重新打开本卷，插件将自动复用您的登录 Cookie 并本地缓存分卷内容，后续翻页不会重复下载。",
                ),
            )
        }

        if (quoteResp.first !in 200..299) {
            return noticeChapter(
                chapter.name,
                listOf("获取分卷信息失败 (HTTP ${quoteResp.first})。该分卷可能尚未收录可阅读的 EPUB 资源。", quoteResp.second.take(240)),
            )
        }

        val quoteJson = unwrapData(json.parseToJsonElement(quoteResp.second).jsonObject)
        val blocked = quoteJson.str("blocked")
        if (blocked.isNotEmpty()) {
            return noticeChapter(
                "Hikarinagi 账户限额提示",
                listOf("服务器返回限制状态：$blocked。请在 Hikarinagi 官网检查您的每日下载额度或账户状态。"),
            )
        }

        val requiredCards = quoteJson["required_cards"]?.jsonPrimitive?.intOrNull ?: 0
        val availableCards = quoteJson["cards"]?.jsonObject?.get("available")?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE
        if (requiredCards > availableCards) {
            return noticeChapter(
                "Hikarinagi 下载卡不足",
                listOf("下载本卷需要 $requiredCards 张下载卡，当前账户可用 $availableCards 张。请在 Hikarinagi 官网补充后再试。"),
            )
        }

        // 3. Create download task
        val createBody = """{"kind":"NOVEL","series_id":$seriesId,"format":"EPUB","item_ids":[$volId],"max_cards":$requiredCards}"""
        val taskResp = postJson("$baseUrl/api/v3/user/me/downloads", createBody)
            ?: return noticeChapter(chapter.name, listOf("创建 Hikarinagi 分卷获取任务失败。"))
        if (taskResp.first !in 200..299) {
            return noticeChapter(chapter.name, listOf("创建下载任务失败 (HTTP ${taskResp.first})。", taskResp.second.take(240)))
        }

        val taskJson = unwrapData(json.parseToJsonElement(taskResp.second).jsonObject)
        val taskId = taskJson["id"]?.jsonPrimitive?.intOrNull
            ?: return noticeChapter(chapter.name, listOf("未能从响应中获取任务 ID。"))

        // 4. Request download manifest
        val manifestResp = postJson("$baseUrl/api/v3/user/me/downloads/$taskId/manifest", """{"max_cards":0}""")
            ?: return noticeChapter(chapter.name, listOf("获取分卷清单元数据失败。"))
        if (manifestResp.first !in 200..299) {
            return noticeChapter(chapter.name, listOf("获取清单失败 (HTTP ${manifestResp.first})。", manifestResp.second.take(240)))
        }

        val manifest = unwrapData(json.parseToJsonElement(manifestResp.second).jsonObject)
        val files = manifest["files"]?.jsonArray
        val firstFile = files?.firstOrNull()?.jsonObject
            ?: return noticeChapter(chapter.name, listOf("分卷清单为空，暂不可阅读。"))

        val epubBytes = assembleEpubFromManifest(taskId, firstFile)
            ?: return noticeChapter(chapter.name, listOf("分卷数据下载或完整性校验失败，请重试。"))

        // Cache locally so subsequent reads/pages are instant and never re-download
        runCatching {
            val tmp = File(epubCacheDir, "vol_${volId}.epub.tmp")
            tmp.writeBytes(epubBytes)
            if (!tmp.renameTo(cachedEpub)) {
                cachedEpub.writeBytes(epubBytes)
                tmp.delete()
            }
        }

        val parsed = runCatching { EpubParser.parse(epubBytes, chapter.name) }.getOrNull()
        if (parsed == null || parsed.blocks.isEmpty()) {
            return noticeChapter(chapter.name, listOf("EPUB 分卷解析失败或不含正文内容。"))
        }
        return parsed
    }

    private fun assembleEpubFromManifest(taskId: Int, fileObj: JsonObject): ByteArray? {
        val fileIdx = fileObj["index"]?.jsonPrimitive?.intOrNull ?: 0
        val entries = fileObj["entries"]?.jsonArray ?: return null
        val isZipEntries = entries.any { it.jsonObject.str("path").isNotEmpty() }

        return if (isZipEntries) {
            val baos = ByteArrayOutputStream(256 * 1024)
            val zos = ZipOutputStream(baos)
            var ok = true
            try {
                for (entryEl in entries) {
                    val entry = entryEl.jsonObject
                    val path = entry.str("path")
                    if (path.isBlank()) continue
                    val data = fetchManifestEntry(taskId, fileIdx, entry)
                    if (data == null) {
                        ok = false
                        break
                    }
                    zos.putNextEntry(ZipEntry(path))
                    zos.write(data)
                    zos.closeEntry()
                }
            } finally {
                runCatching { zos.close() }
            }
            if (ok) baos.toByteArray() else null
        } else {
            val baos = ByteArrayOutputStream(256 * 1024)
            for (entryEl in entries) {
                val data = fetchManifestEntry(taskId, fileIdx, entryEl.jsonObject) ?: return null
                baos.write(data)
            }
            baos.toByteArray()
        }
    }

    private fun fetchManifestEntry(taskId: Int, fileIdx: Int, entry: JsonObject): ByteArray? {
        val kind = entry.str("kind")
        if (kind == "text") {
            return entry.str("data").toByteArray(Charsets.UTF_8)
        }
        val entryIdx = entry["index"]?.jsonPrimitive?.intOrNull ?: return null
        val url = "$baseUrl/api/v3/user/me/downloads/$taskId/files/$fileIdx/chunks/$entryIdx/content"
        val aad = "download:$taskId:$fileIdx:$entryIdx"

        // Matches apps/consumer/web/app/utils/media/file-crypto.ts
        val rawKey = ByteArray(64).also { secureRandom.nextBytes(it) }
        val encodedKey = encodeBase64UrlNoPad(rawKey)
        val reqBody = """{"p":"$encodedKey"}""".toRequestBody("application/json; charset=utf-8".toMediaType())

        val req = Request.Builder()
            .url(url)
            .post(reqBody)
            .headers(
                headers.newBuilder()
                    .set("Accept", "application/octet-stream")
                    .set("Content-Type", "application/json")
                    .build()
            )
            .build()

        val encrypted: ByteArray? = try {
            val resp = rawClient.newCall(req).execute()
            try {
                if (resp.isSuccessful) resp.body?.bytes() else null
            } finally {
                resp.close()
            }
        } catch (_: Throwable) {
            null
        }
        if (encrypted == null || encrypted.size < 28) return null
        return try {
            val aesKeyBytes = ByteArray(32) { i ->
                (rawKey[i].toInt() xor rawKey[i + 32].toInt()).toByte()
            }
            val iv = encrypted.copyOfRange(0, 12)
            val ciphertext = encrypted.copyOfRange(12, encrypted.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKeyBytes, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
            cipher.doFinal(ciphertext)
        } catch (_: Throwable) {
            null
        }
    }

    private fun postJson(url: String, jsonBody: String): Pair<Int, String>? {
        return try {
            val body = jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url(url)
                .post(body)
                .headers(
                    headers.newBuilder()
                        .set("Content-Type", "application/json")
                        .set("Accept", "application/json")
                        .build()
                )
                .build()
            val resp = rawClient.newCall(req).execute()
            try {
                resp.code to resp.body?.string().orEmpty()
            } finally {
                resp.close()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun unwrapData(obj: JsonObject): JsonObject {
        val data = obj["data"]
        return if (data is JsonObject) data else obj
    }

    private fun extractFirstCoverSrc(obj: JsonObject): String? {
        val covers = obj["covers"] as? JsonArray ?: return obj["cover"]?.jsonObject?.str("src")?.takeIf { it.isNotEmpty() }
        for (c in covers) {
            val co = c.jsonObject
            val src = co["media"]?.jsonObject?.str("src")?.takeIf { it.isNotEmpty() }
                ?: co.str("src").takeIf { it.isNotEmpty() }
            if (src != null) return src
        }
        return null
    }

    private fun buildImageUrl(src: String?): String? {
        if (src.isNullOrBlank()) return null
        if (src.startsWith("http://") || src.startsWith("https://")) return src
        return "$IMAGE_CDN/${src.trimStart('/')}?w=600&q=85&f=jpeg"
    }

    private fun parseNovelStatus(raw: String): Int = when (raw.uppercase()) {
        "FINISHED", "COMPLETED" -> SManga.COMPLETED
        "SERIALIZING", "ONGOING" -> SManga.ONGOING
        else -> SManga.UNKNOWN
    }

    private fun extractId(url: String): String =
        url.substringAfterLast('/').substringBefore('?')

    private fun parseQueryParams(url: String): Map<String, String> {
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return emptyMap()
        val map = HashMap<String, String>()
        for (pair in query.split('&')) {
            val kv = pair.split('=', limit = 2)
            if (kv.size == 2) map[kv[0]] = kv[1]
        }
        return map
    }

    private fun JsonObject.str(key: String): String {
        val el: JsonElement = this[key] ?: return ""
        val p = runCatching { el.jsonPrimitive }.getOrNull() ?: return ""
        return if (p.isString) p.content.trim() else p.content.takeUnless { it == "null" }?.trim().orEmpty()
    }

    private fun noticeChapter(title: String, lines: List<String>): NovelChapter =
        NovelChapter(title, lines.map { NovelBlock.Paragraph(it, indent = false) })

    private val onlyReadableDefault: Boolean
        get() = runCatching { preferences.getBoolean(PREF_ONLY_READABLE, true) }.getOrDefault(true)

    override fun getFilterList(): FilterList = FilterList(
        Filter.Header("关键词留空时下方筛选生效"),
        SortFilter(),
        ReadableFilter(onlyReadableDefault),
        StatusFilter(),
    )

    private class SortFilter : Filter.Select<String>(
        "排序方式",
        arrayOf("最多阅读", "最近更新", "发售日 新→旧", "最新收录", "最多浏览", "最多下载"),
    ) {
        private val keys = arrayOf(
            "read_times:desc",
            "revised_at:desc",
            "publication_date:desc",
            "created_at:desc",
            "views:desc",
            "download_times:desc",
        )
        fun selectedValue(): String = keys.getOrElse(state) { "read_times:desc" }
    }

    private class ReadableFilter(defaultVal: Boolean) : Filter.CheckBox("仅显示可阅读作品", defaultVal)

    private class StatusFilter : Filter.Select<String>(
        "连载状态",
        arrayOf("全部", "连载中", "已完结", "休刊"),
    ) {
        private val keys = arrayOf("", "ONGOING", "COMPLETED", "HIATUS")
        fun selectedValue(): String = keys.getOrElse(state) { "" }
    }

    override fun setupExtraPreferences(screen: PreferenceScreen) {
        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_ONLY_READABLE
            title = "默认仅显示可阅读轻小说"
            summary = "过滤尚未收录电子书资源的条目"
            setDefaultValue(true)
        }.let(screen::addPreference)
    }

    private fun encodeBase64UrlNoPad(data: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val sb = StringBuilder((data.size * 4 + 2) / 3)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val hasB1 = i + 1 < data.size
            val hasB2 = i + 2 < data.size
            val b1 = if (hasB1) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) data[i + 2].toInt() and 0xFF else 0
            sb.append(alphabet[(b0 ushr 2) and 0x3F])
            sb.append(alphabet[((b0 shl 4) or (b1 ushr 4)) and 0x3F])
            if (hasB1) sb.append(alphabet[((b1 shl 2) or (b2 ushr 6)) and 0x3F])
            if (hasB2) sb.append(alphabet[b2 and 0x3F])
            i += 3
        }
        return sb.toString()
    }

    companion object {
        private const val IMAGE_CDN = "https://imagesp.yurari.moe"
        private const val PREF_ONLY_READABLE = "hikarinagi_only_readable"

        private val VOLUME_ID_REGEX = Regex("""/light-novel-volumes/(\d+)""")
    }
}
