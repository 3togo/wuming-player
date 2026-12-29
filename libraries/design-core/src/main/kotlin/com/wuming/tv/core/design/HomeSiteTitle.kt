package com.wuming.tv.core.design

/** Format only the home header. Source pickers and saved site names keep their original labels. */
object HomeSiteTitle {
    private val marker = Regex("""[（(]\s*(?:vpn|三[級级])\s*[）)]|三[級级]""", RegexOption.IGNORE_CASE)
    private val separators = Regex("""\s*([┃│|｜-])(?:\s*[┃│|｜-])+\s*""")
    private val spaces = Regex("""\s{2,}""")

    @JvmStatic fun display(name: String?, description: String?, appName: String): String {
        val raw = name.orEmpty()
        val stripped = marker.replace(raw, "")
        val title = if (stripped == raw) raw else stripped
            .trim { it.isWhitespace() || it in "┃│|｜-" }
            .replace(separators, "$1")
            .replace(spaces, " ")
        return title.ifBlank { description?.takeIf { it.isNotBlank() } ?: appName }
    }
}
