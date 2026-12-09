package io.github.ts3mobile.app.updates

internal data class LocalizedReleaseNotes(
    val english: String?,
    val chinese: String?,
    val fallback: String,
) {
    val isBilingual: Boolean
        get() = !english.isNullOrBlank() && !chinese.isNullOrBlank()

    fun resolve(preferChinese: Boolean): String =
        when {
            preferChinese && !chinese.isNullOrBlank() -> chinese
            !preferChinese && !english.isNullOrBlank() -> english
            !english.isNullOrBlank() -> english
            !chinese.isNullOrBlank() -> chinese
            else -> fallback
        }
}

private val LANG_START_MARKER = Regex("""^<!--\s*lang\s*:\s*(en|zh)\s*-->$""", RegexOption.IGNORE_CASE)
private val LANG_END_MARKER = Regex("""^<!--\s*(?:/lang|lang\s*:\s*end)\s*-->$""", RegexOption.IGNORE_CASE)
private val HTML_COMMENT = Regex("""<!--[\s\S]*?-->""")
private val ATX_HEADING = Regex("""^#{1,3}\s+(.+?)\s*#*$""")
private val CHINESE_HEADING = Regex("""^(简体中文|中文更新说明|中文说明|中文摘要|中文)(?:\s|$|[（(\[:：\-—])""")
private val ENGLISH_HEADING =
    Regex(
        """^(?:english(?:\s+release\s+notes|\s+notes|\s+summary)?(?:\s|$|[（(\[:：\-—])|release\s+notes\s*\(\s*english\s*\)$)""",
        RegexOption.IGNORE_CASE,
    )
private val HORIZONTAL_RULE = Regex("""^([-*_])(?:\s*\1){2,}$""")
private val FENCE_DELIMITER = Regex("""^(`{3,}|~{3,})""")
private val NAV_LINK_LINE = Regex("""^(?:\[[^]]+]\([^)]+\)(?:\s*[·|/•\-—]\s*)?)+$""")

/**
 * Splits bilingual GitHub Release notes into English and Simplified Chinese sections so
 * in-app previews and readers default to the device locale while preserving single-language notes.
 */
internal fun parseLocalizedReleaseNotes(rawNotes: String): LocalizedReleaseNotes {
    val normalized = rawNotes.replace("\r\n", "\n").replace('\r', '\n')
    if (normalized.isBlank()) return LocalizedReleaseNotes(null, null, "")
    val fallback = cleanSection(normalized.lines())
    splitByLanguageMarkers(normalized, fallback)?.let { return it }
    splitByLanguageHeadings(normalized, fallback)?.let { return it }
    return LocalizedReleaseNotes(null, null, fallback)
}

private fun splitByLanguageMarkers(
    normalized: String,
    fallback: String,
): LocalizedReleaseNotes? {
    val english = mutableListOf<String>()
    val chinese = mutableListOf<String>()
    var active: MutableList<String>? = null
    var sawMarker = false
    var fenceChar: Char? = null
    for (line in normalized.lines()) {
        val trimmed = line.trim()
        fenceChar = nextFenceState(trimmed, fenceChar)
        if (fenceChar == null) {
            val start = LANG_START_MARKER.matchEntire(trimmed)
            if (start != null) {
                sawMarker = true
                active = if (start.groupValues[1].equals("zh", ignoreCase = true)) chinese else english
                continue
            }
            if (LANG_END_MARKER.matches(trimmed)) {
                sawMarker = true
                active = null
                continue
            }
        }
        active?.add(line)
    }
    if (!sawMarker) return null
    val enText = cleanSection(english).ifBlank { null }
    val zhText = cleanSection(chinese).ifBlank { null }
    return if (enText != null || zhText != null) {
        LocalizedReleaseNotes(enText, zhText, fallback)
    } else {
        null
    }
}

private fun splitByLanguageHeadings(
    normalized: String,
    fallback: String,
): LocalizedReleaseNotes? {
    val lines = normalized.lines()
    var englishHeading: Int? = null
    var chineseHeading: Int? = null
    var fenceChar: Char? = null
    for ((index, line) in lines.withIndex()) {
        val trimmed = line.trim()
        fenceChar = nextFenceState(trimmed, fenceChar)
        if (fenceChar != null) continue
        val title = ATX_HEADING.matchEntire(trimmed)?.groupValues?.get(1)?.trim() ?: continue
        if (chineseHeading == null && CHINESE_HEADING.containsMatchIn(title)) {
            chineseHeading = index
        } else if (englishHeading == null && ENGLISH_HEADING.containsMatchIn(title)) {
            englishHeading = index
        }
    }
    if (englishHeading != null && chineseHeading != null) {
        val (enLines, zhLines) =
            if (englishHeading < chineseHeading) {
                lines.subList(englishHeading, chineseHeading) to lines.subList(chineseHeading, lines.size)
            } else {
                lines.subList(englishHeading, lines.size) to lines.subList(chineseHeading, englishHeading)
            }
        val enText = cleanSection(enLines).ifBlank { null }
        val zhText = cleanSection(zhLines).ifBlank { null }
        if (enText != null && zhText != null) return LocalizedReleaseNotes(enText, zhText, fallback)
    }
    if (chineseHeading != null && chineseHeading > 0) {
        val preamble = cleanSection(stripLeadingNavLines(lines.subList(0, chineseHeading)))
        val zhText = cleanSection(lines.subList(chineseHeading, lines.size))
        if (preamble.isNotBlank() && zhText.isNotBlank() && looksEnglishPreamble(preamble)) {
            return LocalizedReleaseNotes(preamble, zhText, fallback)
        }
    }
    if (englishHeading != null && englishHeading > 0) {
        val preamble = cleanSection(stripLeadingNavLines(lines.subList(0, englishHeading)))
        val enText = cleanSection(lines.subList(englishHeading, lines.size))
        if (preamble.isNotBlank() && enText.isNotBlank() && looksChinesePreamble(preamble)) {
            return LocalizedReleaseNotes(enText, preamble, fallback)
        }
    }
    return null
}

private fun stripLeadingNavLines(lines: List<String>): List<String> {
    var start = 0
    while (start < lines.size) {
        val trimmed = lines[start].trim()
        if (trimmed.isEmpty() || HORIZONTAL_RULE.matches(trimmed) || NAV_LINK_LINE.matches(trimmed)) {
            start++
        } else {
            break
        }
    }
    return lines.subList(start, lines.size)
}

private fun cleanSection(lines: List<String>): String {
    val cleaned = stripCommentsOutsideCodeFences(lines).toMutableList()
    while (cleaned.isNotEmpty() && isBoundaryNoise(cleaned.first())) cleaned.removeAt(0)
    while (cleaned.isNotEmpty() && isBoundaryNoise(cleaned.last())) cleaned.removeAt(cleaned.lastIndex)
    return cleaned.joinToString("\n").trim()
}

private fun stripCommentsOutsideCodeFences(lines: List<String>): List<String> {
    val result = mutableListOf<String>()
    val outsideBuffer = mutableListOf<String>()
    var fenceChar: Char? = null

    fun flushOutside() {
        if (outsideBuffer.isEmpty()) return
        val stripped = HTML_COMMENT.replace(outsideBuffer.joinToString("\n"), "")
        result.addAll(stripped.lines())
        outsideBuffer.clear()
    }

    for (line in lines) {
        val nextFence = nextFenceState(line.trim(), fenceChar)
        if (fenceChar == null && nextFence == null) {
            outsideBuffer.add(line)
        } else {
            flushOutside()
            result.add(line)
        }
        fenceChar = nextFence
    }
    flushOutside()
    return result
}

private fun nextFenceState(
    trimmedLine: String,
    currentFence: Char?,
): Char? {
    val match = FENCE_DELIMITER.find(trimmedLine) ?: return currentFence
    val markerChar = match.value.first()
    return when {
        currentFence == null -> markerChar
        currentFence == markerChar -> null
        else -> currentFence
    }
}

private fun isBoundaryNoise(line: String): Boolean {
    val trimmed = line.trim()
    return trimmed.isEmpty() || HORIZONTAL_RULE.matches(trimmed)
}

private fun looksEnglishPreamble(text: String): Boolean {
    val (han, latin) = countScripts(text)
    val total = han + latin
    return latin >= 12 && total > 0 && han.toDouble() / total < 0.05
}

private fun looksChinesePreamble(text: String): Boolean {
    val (han, latin) = countScripts(text)
    val total = han + latin
    return han >= 4 && total > 0 && han.toDouble() / total >= 0.08
}

private fun countScripts(text: String): Pair<Int, Int> {
    var han = 0
    var latin = 0
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        when {
            Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN -> han++
            codePoint in 'A'.code..'Z'.code || codePoint in 'a'.code..'z'.code -> latin++
        }
        index += Character.charCount(codePoint)
    }
    return han to latin
}
