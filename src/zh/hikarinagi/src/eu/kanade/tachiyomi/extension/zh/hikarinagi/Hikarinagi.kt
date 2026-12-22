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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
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

    private val json: Json
        get() = Json.Default

    private fun epubCacheDir(): File =
        File(fontCacheDir.parentFile ?: fontCacheDir, "hikarinagi_epub_cache").apply {
            runCatching { mkdirs() }
        }

    override fun headersBuilder(): Headers.Builder = super.headersBuilder()
        .set("Accept", "application/json, text/plain, */*")
        .set("Accept-Language", "zh-CN,zh;q=0.9")
        .set("Referer", "$baseUrl/light-novels")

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
        val root = json.parseToJsonElement(response.body?.string().orEmpty()).asObj()
            ?: return MangasPage(emptyList(), false)
        val data = root.obj("data") ?: return MangasPage(emptyList(), false)
        val groups = data.arr("groups") ?: return MangasPage(emptyList(), false)

        val mangas = ArrayList<SManga>()
        for (groupEl in groups) {
            val g = groupEl.asObj() ?: continue
            if (g.str("type") != "light_novel") continue
            val items = g.arr("items") ?: continue
            for (itemEl in items) {
                val item = itemEl.asObj() ?: continue
                val id = item.intVal("id") ?: continue
                val title = item.str("title").ifBlank { item.str("name_cn") }.ifBlank { item.str("name") }
                if (title.isEmpty()) continue
                val coverSrc = item.obj("cover")?.str("src")
                mangas.add(
                    SManga.create().apply {
                        url = "/light-novels/$id"
                        this.title = title
                        thumbnail_url = buildImageUrl(coverSrc)
                            ?: buildVirtualCoverUrl(title, "", "Hikarinagi")
                    }
                )
            }
        }
        return MangasPage(mangas, false)
    }

    private fun parseBrowseResponse(response: Response): MangasPage {
        val root = json.parseToJsonElement(response.body?.string().orEmpty()).asObj()
            ?: return MangasPage(emptyList(), false)
        val listObj = root.obj("list") ?: root.obj("data") ?: root
        val items: JsonArray = listObj.arr("items")
            ?: listObj.arr("data")
            ?: root.obj("ranking")?.arr("items")
            ?: return MangasPage(emptyList(), false)

        val mangas = ArrayList<SManga>(items.size)
        for (el in items) {
            val obj = el.asObj() ?: continue
            val id = obj.intVal("id") ?: continue
            val title = obj.str("name_cn").ifBlank { obj.str("name") }
            if (title.isEmpty()) continue

            val coverSrc = extractFirstCoverSrc(obj)
            val authorName = obj.obj("author")?.str("name")?.takeIf { it.isNotEmpty() }
            val bunkoName = obj.obj("bunko")?.str("name")?.takeIf { it.isNotEmpty() }

            mangas.add(
                SManga.create().apply {
                    url = "/light-novels/$id"
                    this.title = title
                    author = authorName
                    thumbnail_url = buildImageUrl(coverSrc)
                        ?: buildVirtualCoverUrl(title, authorName.orEmpty(), bunkoName?.ifBlank { "Hikarinagi" } ?: "Hikarinagi")
                    status = parseNovelStatus(obj.str("novel_status").ifBlank { obj.str("publication_status") })
                }
            )
        }

        val currentPage = response.request.url.queryParameter("page")?.toIntOrNull() ?: 1
        val metaObj = listObj.obj("meta") ?: listObj.obj("pagination")
        val totalPages = metaObj?.intVal("total_pages")
            ?: metaObj?.intVal("totalPages")
            ?: listObj.intVal("total_pages")
        val hasNext = if (totalPages != null) currentPage < totalPages else mangas.size >= 40
        return MangasPage(mangas, hasNext)
    }

    override fun mangaDetailsRequest(manga: SManga): Request {
        val id = extractId(manga.url)
        return GET("$baseUrl/api/pages/light-novels/$id", headers)
    }

    override fun mangaDetailsParse(response: Response): SManga {
        val root = json.parseToJsonElement(response.body?.string().orEmpty()).asObj() ?: return SManga.create()
        val novel = root.obj("light_novel") ?: return SManga.create()
        val titleCn = novel.str("name_cn")
        val titleJp = novel.str("name")
        val displayTitle = titleCn.ifBlank { titleJp }

        val coverSrc = extractFirstCoverSrc(novel)

        var authorName: String? = novel.obj("author")?.str("name")?.takeIf { it.isNotEmpty() }
        var artistName: String? = null
        root.arr("people")?.forEach { pe ->
            val p = pe.asObj() ?: return@forEach
            val role = (p.str("code").ifBlank { p.str("relation") }.ifBlank { p.str("role") }).uppercase()
            val personObj = p.obj("person")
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

        val tags = root.arr("tags")?.mapNotNull { te ->
            val to = te.asObj() ?: return@mapNotNull null
            to.obj("tag")?.str("name")?.takeIf { it.isNotEmpty() }
                ?: to.str("name").takeIf { it.isNotEmpty() }
        }?.distinct().orEmpty()

        val summary = novel.str("summary_cn").ifBlank { novel.str("summary") }.ifBlank { novel.str("description") }
        val bunko = novel.obj("bunko")?.str("name")?.takeIf { it.isNotEmpty() }
            ?: root.arr("sets")?.firstOrNull()?.asObj()?.str("name")?.takeIf { it.isNotEmpty() }
        val rating = root.obj("rate_stats")?.doubleVal("average")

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
            status = parseNovelStatus(novel.str("novel_status").ifBlank { novel.str("publication_status") })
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
        val root = json.parseToJsonElement(response.body?.string().orEmpty()).asObj() ?: return emptyList()
        val novel = root.obj("light_novel") ?: return emptyList()
        val seriesId = novel.intVal("id") ?: return emptyList()

        // Prefer volumes from sets (preserves edition grouping), fallback to flat volumes[]
        val volumePairs = ArrayList<Pair<String, JsonObject>>()
        val seenVolIds = HashSet<Int>()

        root.arr("sets")?.forEach { setEl ->
            val setObj = setEl.asObj() ?: return@forEach
            val setName = setObj.str("name")
            setObj.arr("volumes")?.forEach { vEl ->
                val v = vEl.asObj() ?: return@forEach
                val vid = v.intVal("id") ?: return@forEach
                if (seenVolIds.add(vid)) {
                    volumePairs.add(setName to v)
                }
            }
        }
        root.arr("volumes")?.forEach { vEl ->
            val v = vEl.asObj() ?: return@forEach
            val vid = v.intVal("id") ?: return@forEach
            if (seenVolIds.add(vid)) {
                volumePairs.add("" to v)
            }
        }

        val chapters = ArrayList<SChapter>()
        for ((setName, vol) in volumePairs) {
            val volId = vol.intVal("id") ?: continue
            val label = vol.str("volume_label").ifBlank { vol.str("volume_number") }
            val volName = vol.str("name_cn").ifBlank { vol.str("name") }
            val readable = vol.boolVal("online_reading_available") ?: vol.boolVal("readable") ?: true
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
                    chapter_number = vol.str("volume_number").toFloatOrNull()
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
        val cacheDir = epubCacheDir()
        val cachedEpub = File(cacheDir, "vol_${volId}.epub")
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

        val quoteRoot = runCatching { json.parseToJsonElement(quoteResp.second).asObj() }.getOrNull()
            ?: return noticeChapter(chapter.name, listOf("分卷响应格式异常，请稍后重试。"))
        val quoteJson = unwrapData(quoteRoot)
        val blocked = quoteJson.str("blocked")
        if (blocked.isNotEmpty()) {
            return noticeChapter(
                "Hikarinagi 账户限额提示",
                listOf("服务器返回限制状态：$blocked。请在 Hikarinagi 官网检查您的每日下载额度或账户状态。"),
            )
        }

        val requiredCards = quoteJson.intVal("required_cards") ?: 0
        val availableCards = quoteJson.obj("cards")?.intVal("available") ?: Int.MAX_VALUE
        if (requiredCards > availableCards) {
            return noticeChapter(
                "Hikarinagi 下载卡不足",
                listOf(
                    "下载本卷需要 $requiredCards 张下载卡，当前账户可用 $availableCards 张。请在 Hikarinagi 官网补充后再试。",
                    "提示：不想消耗下载卡时，可点击右上角「WebView / 浏览器」图标直接用官网在线阅读本卷（不扣下载卡）；也可换用仓库中的【轻之国度】、【哔哩轻小说】、【哔哩轻小说文库】或【轻小说百科】免费阅读。",
                ),
            )
        }

        // 3. Create download task
        val createBody = """{"kind":"NOVEL","series_id":$seriesId,"format":"EPUB","item_ids":[$volId],"max_cards":$requiredCards}"""
        val taskResp = postJson("$baseUrl/api/v3/user/me/downloads", createBody)
            ?: return noticeChapter(chapter.name, listOf("创建 Hikarinagi 分卷获取任务失败。"))
        if (taskResp.first !in 200..299) {
            return noticeChapter(chapter.name, listOf("创建下载任务失败 (HTTP ${taskResp.first})。", taskResp.second.take(240)))
        }

        val taskRoot = runCatching { json.parseToJsonElement(taskResp.second).asObj() }.getOrNull()
            ?: return noticeChapter(chapter.name, listOf("下载任务响应格式异常。"))
        val taskJson = unwrapData(taskRoot)
        val taskId = taskJson.intVal("id")
            ?: return noticeChapter(chapter.name, listOf("未能从响应中获取任务 ID。"))

        // 4. Request download manifest
        val manifestResp = postJson("$baseUrl/api/v3/user/me/downloads/$taskId/manifest", """{"max_cards":0}""")
            ?: return noticeChapter(chapter.name, listOf("获取分卷清单元数据失败。"))
        if (manifestResp.first !in 200..299) {
            return noticeChapter(chapter.name, listOf("获取清单失败 (HTTP ${manifestResp.first})。", manifestResp.second.take(240)))
        }

        val manifestRoot = runCatching { json.parseToJsonElement(manifestResp.second).asObj() }.getOrNull()
            ?: return noticeChapter(chapter.name, listOf("分卷清单响应格式异常。"))
        val manifest = unwrapData(manifestRoot)
        val files = manifest.arr("files")
        val firstFile = files?.firstOrNull()?.asObj()
            ?: return noticeChapter(chapter.name, listOf("分卷清单为空，暂不可阅读。"))

        val epubBytes = assembleEpubFromManifest(taskId, firstFile)
            ?: return noticeChapter(chapter.name, listOf("分卷数据下载或完整性校验失败，请重试。"))

        // Cache locally so subsequent reads/pages are instant and never re-download
        runCatching {
            val tmp = File(cacheDir, "vol_${volId}.epub.tmp")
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
        val fileIdx = fileObj.intVal("index") ?: 0
        val entries = fileObj.arr("entries") ?: return null
        val isZipEntries = entries.any { it.asObj()?.str("path").orEmpty().isNotEmpty() }

        return if (isZipEntries) {
            val baos = ByteArrayOutputStream(256 * 1024)
            val zos = ZipOutputStream(baos)
            var ok = true
            try {
                for (entryEl in entries) {
                    val entry = entryEl.asObj() ?: continue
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
                val entry = entryEl.asObj() ?: return null
                val data = fetchManifestEntry(taskId, fileIdx, entry) ?: return null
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
        val entryIdx = entry.intVal("index") ?: return null
        val url = "$baseUrl/api/v3/user/me/downloads/$taskId/files/$fileIdx/chunks/$entryIdx/content"
        val aad = "download:$taskId:$fileIdx:$entryIdx"

        // Matches apps/consumer/web/app/utils/media/file-crypto.ts
        val rawKey = ByteArray(64).also { SecureRandom().nextBytes(it) }
        val encodedKey = encodeBase64UrlNoPad(rawKey)
        val reqBody = """{"p":"$encodedKey"}""".toRequestBody("application/json; charset=utf-8".toMediaType())

        val req = Request.Builder()
            .url(url)
            .post(reqBody)
            .headers(
                headers.newBuilder()
                    .set("Origin", baseUrl)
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
                        .set("Origin", baseUrl)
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
        val covers = obj.arr("covers") ?: return obj.obj("cover")?.str("src")?.takeIf { it.isNotEmpty() }
        for (c in covers) {
            val co = c.asObj() ?: continue
            val src = co.obj("media")?.str("src")?.takeIf { it.isNotEmpty() }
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

    private fun JsonElement?.asObj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.asArr(): JsonArray? = this as? JsonArray
    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
    private fun JsonObject.intVal(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.boolVal(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.doubleVal(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.str(key: String): String {
        val p = this[key] as? JsonPrimitive ?: return ""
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
