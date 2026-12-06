package dev.mozkey.panta.patches.theme

import com.akshaykadam.pixelboard.patches.gboard.shared.childElements
import com.akshaykadam.pixelboard.patches.shared.Constants.COMPATIBILITY_GBOARD
import com.akshaykadam.pixelboard.patches.shared.ResourcePatchContext
import com.akshaykadam.pixelboard.patches.shared.resourcePatch
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.w3c.dom.Document
import org.w3c.dom.Element

private const val BASE_THEME = "blue"
private const val NEW_THEME = "science"
private const val THEME_SPEC_STRING_NAME = "mozkey_theme_spec"
private const val THEME_TITLE_STRING_NAME = "mozkey_theme_title"
private const val THEME_SPEC_VALUE = "assets:theme_package_metadata_color_$NEW_THEME.binarypb"
private const val BASE_THEME_SPEC_VALUE = "assets:theme_package_metadata_color_$BASE_THEME.binarypb"
private const val THEME_TITLE_VALUE = "Science"

private const val SCIENCE_BLUE = 0xFF1C3177L
private const val SCIENCE_SUB = 0xFF7F96C2L

private val SCIENCE_COLORS: Map<String, Long> = mapOf(
    "default_keyboard_background_secondary_color" to 0xFF13235AL,
    "default_keyboard_background_primary_color" to SCIENCE_BLUE,
    "default_generic_accent_color" to SCIENCE_SUB,
    "default_generic_accent_color_pressed" to 0xFF5D75A8L,
    "default_bordered_key_color" to 0xFF2E4488L,
    "default_bordered_key_color_pressed" to 0xFFC9D2E6L,
    "default_bordered_key_dark_color" to 0xFF253A80L,
    "default_bordered_key_dark_color_pressed" to 0xFFBCC6DFL,
    "color_generic_extension_background_activated" to 0xFF0F1D4AL,
    "color_bottom_indicator_active" to 0xFFF7BB25L,
    "inline_space_animation_color" to 0xFFFFFFFFL,
)

internal val pantaScienceThemeResourcePatch = resourcePatch(
    description = "Generate Science Tokyo built-in color theme dynamically from Gboard's Blue theme.",
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    execute {
        generateScienceThemeAssets()
        registerScienceThemeInResources()
    }
}

context(context: ResourcePatchContext)
private fun generateScienceThemeAssets() = with(context) {
    val baseSheetFile = get("assets/theme/style_sheet_color_$BASE_THEME.binarypb", false)
    val baseBorderFile = get("assets/theme/style_sheet_color_${BASE_THEME}_border.binarypb", false)
    val baseMetaFile = get("assets/theme/theme_package_metadata_color_$BASE_THEME.binarypb", false)

    check(baseSheetFile.isFile && baseBorderFile.isFile && baseMetaFile.isFile) {
        "Base Gboard Blue theme assets not found under assets/theme/"
    }

    val scienceSheet = buildScienceStyleSheet(baseSheetFile.readBytes())
    val scienceMeta = renameMetadataTheme(baseMetaFile.readBytes(), BASE_THEME, NEW_THEME)

    get("assets/theme/style_sheet_color_$NEW_THEME.binarypb", false).writeBytes(scienceSheet)
    get("assets/theme/style_sheet_color_${NEW_THEME}_border.binarypb", false).writeBytes(baseBorderFile.readBytes())
    get("assets/theme/theme_package_metadata_color_$NEW_THEME.binarypb", false).writeBytes(scienceMeta)
}

context(context: ResourcePatchContext)
private fun registerScienceThemeInResources() = with(context) {
    val stringMap = mutableMapOf<String, String>()
    document("res/values/strings.xml").use { stringsDoc ->
        val root = stringsDoc.documentElement
        root.childElements("string").forEach { el ->
            stringMap[el.getAttribute("name")] = el.textContent.trim()
        }
        ensureString(stringsDoc, root, THEME_SPEC_STRING_NAME, THEME_SPEC_VALUE)
        ensureString(stringsDoc, root, THEME_TITLE_STRING_NAME, THEME_TITLE_VALUE)
        stringMap[THEME_SPEC_STRING_NAME] = THEME_SPEC_VALUE
        stringMap[THEME_TITLE_STRING_NAME] = THEME_TITLE_VALUE
    }

    document("res/values/arrays.xml").use { arraysDoc ->
        val registered = registerScienceThemeInArrays(arraysDoc, stringMap)
        check(registered > 0) {
            "Could not locate Gboard color theme arrays referencing $BASE_THEME_SPEC_VALUE in res/values/arrays.xml"
        }
    }
}

internal fun registerScienceThemeInArrays(
    arraysDoc: Document,
    stringValues: Map<String, String>,
): Int {
    val root = arraysDoc.documentElement
    var updatedCount = 0
    root.childElements().forEach { arrayEl ->
        if (arrayEl.tagName != "string-array" && arrayEl.tagName != "array") return@forEach
        val items = arrayEl.childElements("item").toList()
        if (items.isEmpty()) return@forEach

        val resolved = items.map { item -> resolveStringValue(item.textContent.trim(), stringValues) }
        if (resolved.none { it == BASE_THEME_SPEC_VALUE }) return@forEach
        if (resolved.any { it == THEME_SPEC_VALUE }) {
            updatedCount++
            return@forEach
        }

        // Distinguish theme-spec list array (almost all entries start with "assets:") from
        // spec/title pair array (alternating "assets:..." and display title).
        val specCount = resolved.count { it.startsWith("assets:") }
        val isPairArray = resolved.size >= 4 && specCount * 2 <= resolved.size + 1

        val specItem = arraysDoc.createElement("item").apply {
            textContent = "@string/$THEME_SPEC_STRING_NAME"
        }
        arrayEl.appendChild(specItem)
        if (isPairArray) {
            val titleItem = arraysDoc.createElement("item").apply {
                textContent = "@string/$THEME_TITLE_STRING_NAME"
            }
            arrayEl.appendChild(titleItem)
        }
        updatedCount++
    }
    return updatedCount
}

private fun ensureString(doc: Document, root: Element, name: String, value: String) {
    val existing = root.childElements("string").firstOrNull { it.getAttribute("name") == name }
    if (existing != null) {
        existing.textContent = value
        return
    }
    val node = doc.createElement("string")
    node.setAttribute("name", name)
    node.textContent = value
    root.appendChild(node)
}

private fun resolveStringValue(raw: String, stringValues: Map<String, String>): String {
    var cur = raw
    val seen = mutableSetOf<String>()
    while (cur.startsWith("@string/")) {
        val key = cur.removePrefix("@string/")
        if (!seen.add(key)) break
        cur = stringValues[key] ?: break
    }
    return cur
}

// ---- Minimal Protobuf Wire Codec (exact port of make_theme.py) ----

private data class PbField(
    val fieldNumber: Int,
    val wireType: Int,
    val varint: Long = 0L,
    val bytes: ByteArray = ByteArray(0),
)

internal fun buildScienceStyleSheet(blueSheetBytes: ByteArray): ByteArray {
    val parsed = parsePb(blueSheetBytes)
    val seen = mutableSetOf<String>()
    val rebuilt = parsed.map { field ->
        when {
            field.fieldNumber == 1 && field.wireType == 2 -> {
                val inner = recolorPb(parsePb(field.bytes), SCIENCE_SUB)
                field.copy(bytes = encodePb(inner))
            }
            field.fieldNumber == 2 && field.wireType == 2 -> {
                val entry = parsePb(field.bytes)
                val name = entry.firstOrNull()?.bytes?.let { String(it, StandardCharsets.UTF_8) }
                val targetColor = if (name != null) SCIENCE_COLORS[name] else null
                if (targetColor != null && name != null) {
                    seen.add(name)
                    field.copy(bytes = encodePb(recolorPb(entry, targetColor)))
                } else {
                    field
                }
            }
            else -> field
        }
    }
    val missing = SCIENCE_COLORS.keys - seen
    check(missing.isEmpty()) {
        "Expected Blue theme color entries missing from Gboard style sheet: ${missing.sorted()}"
    }
    return encodePb(rebuilt)
}

internal fun renameMetadataTheme(metaBytes: ByteArray, baseName: String, newName: String): ByteArray {
    val from = "style_sheet_color_$baseName".toByteArray(StandardCharsets.UTF_8)
    val to = "style_sheet_color_$newName".toByteArray(StandardCharsets.UTF_8)
    val prefix = "style_sheet_color_".toByteArray(StandardCharsets.UTF_8)

    fun transform(fields: List<PbField>): List<PbField> = fields.map { f ->
        if (f.wireType != 2) return@map f
        when {
            startsWithBytes(f.bytes, prefix) -> {
                val text = String(f.bytes, StandardCharsets.UTF_8)
                    .replace(String(from, StandardCharsets.UTF_8), String(to, StandardCharsets.UTF_8))
                f.copy(bytes = text.toByteArray(StandardCharsets.UTF_8))
            }
            f.fieldNumber == 3 -> f.copy(bytes = encodePb(transform(parsePb(f.bytes))))
            else -> f
        }
    }

    return encodePb(transform(parsePb(metaBytes)))
}

private fun recolorPb(fields: List<PbField>, argb: Long): List<PbField> = fields.map { f ->
    if (f.wireType == 2 && f.fieldNumber != 1) {
        val inner = parsePb(f.bytes)
        if (inner.isNotEmpty() && inner[0].fieldNumber == 1 && inner[0].wireType == 0) {
            val updated = listOf(PbField(1, 0, varint = argb)) + inner.drop(1)
            return@map f.copy(bytes = encodePb(updated))
        }
    }
    f
}

private fun parsePb(data: ByteArray): List<PbField> {
    val out = mutableListOf<PbField>()
    var i = 0
    while (i < data.size) {
        val (key, next) = readVarint(data, i)
        i = next
        val fieldNumber = (key ushr 3).toInt()
        val wireType = (key and 7L).toInt()
        when (wireType) {
            0 -> {
                val (v, n) = readVarint(data, i)
                i = n
                out.add(PbField(fieldNumber, wireType, varint = v))
            }
            2 -> {
                val (len, n) = readVarint(data, i)
                i = n
                val slice = data.copyOfRange(i, i + len.toInt())
                i += len.toInt()
                out.add(PbField(fieldNumber, wireType, bytes = slice))
            }
            5 -> {
                out.add(PbField(fieldNumber, wireType, bytes = data.copyOfRange(i, i + 4)))
                i += 4
            }
            1 -> {
                out.add(PbField(fieldNumber, wireType, bytes = data.copyOfRange(i, i + 8)))
                i += 8
            }
            else -> error("Unsupported protobuf wire type: $wireType")
        }
    }
    return out
}

private fun encodePb(fields: List<PbField>): ByteArray {
    val out = ByteArrayOutputStream()
    for (f in fields) {
        writeVarint(out, ((f.fieldNumber.toLong() shl 3) or f.wireType.toLong()))
        when (f.wireType) {
            0 -> writeVarint(out, f.varint)
            2 -> {
                writeVarint(out, f.bytes.size.toLong())
                out.write(f.bytes)
            }
            else -> out.write(f.bytes)
        }
    }
    return out.toByteArray()
}

private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int> {
    var result = 0L
    var shift = 0
    var i = start
    while (true) {
        val b = data[i++].toInt() and 0xFF
        result = result or ((b and 0x7F).toLong() shl shift)
        if ((b and 0x80) == 0) return result to i
        shift += 7
    }
}

private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
    var v = value
    while (true) {
        val c = (v and 0x7FL).toInt()
        v = v ushr 7
        if (v == 0L) {
            out.write(c)
            return
        }
        out.write(c or 0x80)
    }
}

private fun startsWithBytes(data: ByteArray, prefix: ByteArray): Boolean {
    if (data.size < prefix.size) return false
    for (idx in prefix.indices) {
        if (data[idx] != prefix[idx]) return false
    }
    return true
}
