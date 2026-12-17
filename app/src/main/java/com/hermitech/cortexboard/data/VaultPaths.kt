package com.hermitech.cortexboard.data

/** File paths for exported notes that are valid on Windows, macOS, Linux and Obsidian, and never overwrite each other. */
object VaultPaths {
    private val BAD = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    fun name(title: String): String = title.replace(BAD, "_").trim(' ', '.').take(120).ifBlank { "Untitled" }

    /** Folders may nest with "/", but never climb out of the vault. */
    fun folder(folder: String): String = folder.split('/').map { name(it.ifBlank { "_" }) }.joinToString("/")

    /** Case-insensitive, because Windows and macOS treat "Plan" and "plan" as one file. */
    fun unique(path: String, used: MutableSet<String>): String {
        var p = path; var i = 2
        while (!used.add(p.lowercase())) p = "$path (${i++})"
        return p
    }
}
