package io.github.pocketeditor.core

enum class Language(val label: String, vararg val extensions: String) {
    PLAIN("Plain text", "txt", "log", "csv", "tsv"),
    JSON("JSON", "json", "geojson", "webmanifest", "ipynb", "har"),
    JSON_LINES("JSON Lines", "jsonl", "ndjson"),
    XML("XML / HTML", "xml", "html", "htm", "svg", "xhtml", "plist"),
    YAML("YAML", "yaml", "yml"),
    MARKDOWN("Markdown", "md", "markdown"),
    CONFIG("INI / TOML", "ini", "toml", "properties", "conf", "cfg", "env"),
    JAVASCRIPT("JavaScript", "js", "mjs", "cjs", "ts", "jsx", "tsx", "json5", "jsonc"),
    KOTLIN("Kotlin / Java", "kt", "kts", "java", "gradle"),
    PYTHON("Python", "py"),
    C_LIKE("C-like", "c", "h", "cpp", "hpp", "cc", "cs", "go", "rs", "swift", "php"),
    CSS("CSS", "css", "scss", "less"),
    SHELL("Shell", "sh", "bash", "zsh"),
    SQL("SQL", "sql");

    companion object {
        /** By extension first; files without a known one are JSON if they look like it. */
        fun detect(name: String, text: CharSequence): Language {
            val ext = name.substringAfterLast('.', "").lowercase()
            entries.firstOrNull { ext in it.extensions }?.let { return it }
            return when (text.firstOrNull { !it.isWhitespace() }) {
                '{', '[' -> if (Json.validate(text.toString()) == null) JSON else PLAIN
                else -> PLAIN
            }
        }
    }
}
