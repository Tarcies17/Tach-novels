package eu.kanade.tachiyomi.lib.novelrenderer

sealed class NovelBlock {
    data class Heading(val text: String, val level: Int = 1) : NovelBlock()
    data class Paragraph(val text: String, val indent: Boolean = true) : NovelBlock()
    data class Image(val url: String, val referer: String? = null) : NovelBlock()
    data class InlineImage(val bytes: ByteArray, val mimeType: String = "image/jpeg") : NovelBlock()
    object Separator : NovelBlock()
}

data class NovelChapter(
    val title: String,
    val blocks: List<NovelBlock>,
)

enum class RenderTheme(
    val key: String,
    val displayName: String,
    val bgRgb: Int,
    val textRgb: Int,
    val mutedRgb: Int,
    val accentRgb: Int,
) {
    SEPIA(
        key = "sepia",
        displayName = "米白纸张 (护眼默认)",
        bgRgb = 0xF5EFE0,
        textRgb = 0x2C241B,
        mutedRgb = 0x8C7D6B,
        accentRgb = 0xA67C52,
    ),
    WHITE(
        key = "white",
        displayName = "纯白日间",
        bgRgb = 0xFFFFFF,
        textRgb = 0x1C1C1E,
        mutedRgb = 0x8E8E93,
        accentRgb = 0x3A7AFE,
    ),
    GREEN(
        key = "green",
        displayName = "豆沙护眼绿",
        bgRgb = 0xDCE8D8,
        textRgb = 0x1F2E1F,
        mutedRgb = 0x5F755F,
        accentRgb = 0x3D7A52,
    ),
    DARK(
        key = "dark",
        displayName = "深灰夜间",
        bgRgb = 0x1C1C1E,
        textRgb = 0xD1D1D6,
        mutedRgb = 0x7A7A85,
        accentRgb = 0x6495ED,
    ),
    OLED(
        key = "oled",
        displayName = "纯黑 OLED 夜间",
        bgRgb = 0x000000,
        textRgb = 0xC4C4CA,
        mutedRgb = 0x666670,
        accentRgb = 0x5E8CE0,
    );

    companion object {
        fun fromKey(key: String?): RenderTheme =
            values().firstOrNull { it.key.equals(key, ignoreCase = true) } ?: SEPIA
    }
}

enum class PagePreset(
    val key: String,
    val displayName: String,
    val width: Int,
    val height: Int,
) {
    PHONE_PORTRAIT("phone", "手机竖屏 (1080×1920)", 1080, 1920),
    PHONE_TALL("tall", "手机长页 (1080×2340)", 1080, 2340),
    TABLET("tablet", "iPad 宽屏 (1440×1920)", 1440, 1920);

    companion object {
        fun fromKey(key: String?): PagePreset =
            values().firstOrNull { it.key.equals(key, ignoreCase = true) } ?: PHONE_PORTRAIT
    }
}

data class RenderConfig(
    val pageWidth: Int = 1080,
    val pageHeight: Int = 1920,
    val fontSize: Int = 44,
    val lineSpacingFactor: Float = 1.62f,
    val paragraphSpacingFactor: Float = 0.55f,
    val paddingHorizontal: Int = 72,
    val paddingTop: Int = 112,
    val paddingBottom: Int = 96,
    val theme: RenderTheme = RenderTheme.SEPIA,
    val showHeaderFooter: Boolean = true,
    val indentParagraphs: Boolean = true,
    val fontChoice: String = "lxgw",
    val customFontUrl: String = "",
) {
    val contentWidth: Int get() = (pageWidth - paddingHorizontal * 2).coerceAtLeast(240)
    val contentHeight: Int get() = (pageHeight - paddingTop - paddingBottom).coerceAtLeast(320)
    val lineHeight: Int get() = (fontSize * lineSpacingFactor).toInt().coerceAtLeast(fontSize + 4)
    val paragraphGap: Int get() = (fontSize * paragraphSpacingFactor).toInt().coerceAtLeast(8)

    fun settingsHash(): String =
        "${pageWidth}x${pageHeight}_${fontSize}_${(lineSpacingFactor * 100).toInt()}_${theme.key}_${showHeaderFooter}_${indentParagraphs}_${fontChoice}_${customFontUrl.hashCode()}"
}
