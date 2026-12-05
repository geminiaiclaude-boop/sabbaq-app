package app.sabbaq.core

/**
 * A web page's text for reading in the app (Gemini 279 #259: the privacy policy without a connection): scripts and styles
 * out, a block's end a line break, the tags out, the common entities read, blank runs folded.
 */
object HtmlText {
    // Flags as options, never inline: the remote engine's JavaScript refuses «(?is)»; «[\\s\\S]» spans lines.
    private val DROP = Regex("<(script|style|head)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE)
    private val BREAK = Regex("<br\\s*/?>|</(p|div|li|h[1-6]|tr|section|ul|ol)>", RegexOption.IGNORE_CASE)
    private val TAG = Regex("<[^>]*>")
    private val NUMERIC = Regex("&#(x[0-9a-fA-F]{1,6}|[0-9]{1,7});")

    fun plain(html: String): String {
        var t = DROP.replace(html, "")
        t = BREAK.replace(t, "\n")
        t = TAG.replace(t, "")
        t = NUMERIC.replace(t) { m ->
            val v = m.groupValues[1]
            val code = if (v.startsWith("x") || v.startsWith("X")) v.drop(1).toIntOrNull(16) else v.toIntOrNull()
            if (code != null && code in 1..0x10FFFF && code !in 0xD800..0xDFFF) codePointText(code) else ""
        }
        t = t.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&amp;", "&")
        return t.lines().map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .fold(ArrayList<String>()) { acc, line -> if (line.isEmpty() && (acc.isEmpty() || acc.last().isEmpty())) acc else acc.apply { add(line) } }
            .joinToString("\n").trim()
    }

    private fun codePointText(code: Int): String =
        if (code < 0x10000) code.toChar().toString()
        else { val c = code - 0x10000; charArrayOf((0xD800 + (c shr 10)).toChar(), (0xDC00 + (c and 0x3FF)).toChar()).concatToString() }
}
