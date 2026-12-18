package to.chatnoir.news

/**
 * pureNews の JapaneseParagraphFormatter を移植。
 * 長い日本語段落を、鉤括弧・括弧の対応を見ながら文単位で
 * 読みやすい長さ（2〜3文程度）の段落へ分割する。
 */
object JapaneseParagraphFormatter {

    fun format(rawParagraphs: List<String>): List<String> {
        val result = mutableListOf<String>()
        for (raw in rawParagraphs) {
            val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
            for (line in normalized.split(Regex("""\n+"""))) {
                val trimmed = line.replace(Regex("""[ \t\u00A0]+"""), " ").trim()
                if (trimmed.isEmpty()) continue
                if (trimmed.startsWith("■ ") || trimmed.length <= 130) {
                    result.add(trimmed)
                } else {
                    result.addAll(splitLongJapaneseParagraph(trimmed))
                }
            }
        }
        return result.distinct()
    }

    private fun splitLongJapaneseParagraph(text: String): List<String> {
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        var quoteDepth = 0
        var parenDepth = 0
        for (i in text.indices) {
            val ch = text[i]
            current.append(ch)
            when (ch) {
                '「', '『', '【' -> quoteDepth++
                '」', '』', '】' -> if (quoteDepth > 0) quoteDepth--
                '（', '(' -> parenDepth++
                '）', ')' -> if (parenDepth > 0) parenDepth--
            }
            if (ch == '。' && quoteDepth == 0 && parenDepth == 0) {
                val nextChar = text.getOrNull(i + 1)
                val followedByClosing =
                    nextChar == '」' || nextChar == '』' || nextChar == '）' || nextChar == ')'
                if (!followedByClosing && current.length >= 75 && (text.length - i) >= 20) {
                    val piece = current.toString().trim()
                    if (piece.isNotEmpty()) chunks.add(piece)
                    current.clear()
                }
            }
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) {
            if (tail.length < 18 && chunks.isNotEmpty()) {
                val last = chunks.removeAt(chunks.lastIndex)
                chunks.add("$last$tail")
            } else {
                chunks.add(tail)
            }
        }
        return chunks
    }
}
