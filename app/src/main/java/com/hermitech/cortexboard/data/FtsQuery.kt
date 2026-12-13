package com.hermitech.cortexboard.data

/**
 * Builds safe FTS4 MATCH expressions from free text. Only letters and digits survive, because
 * FTS4 treats '-', '"', '*', ':' and friends as operators and a stray one throws.
 */
object FtsQuery {
    const val MAX_TERMS = 8

    val STOP = setOf(
        "the", "a", "an", "and", "or", "of", "to", "in", "on", "for", "with", "is", "are", "was", "be", "it", "this",
        "that", "my", "me", "i", "you", "what", "how", "about", "do", "does", "did", "can", "could", "should", "would",
        "from", "at", "by", "as", "all", "any", "some", "please", "tell", "show", "find", "make", "create", "list",
        "note", "notes", "task", "tasks", "board", "today", "now", "then", "there", "have", "has", "had", "will",
    )

    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    /**
     * Every word as a prefix ("vis tok" → "vis* tok*"); null when nothing searchable is left.
     * Lowercased: FTS matching ignores case anyway, and an uppercase OR/AND/NOT/NEAR typed by
     * the user would otherwise be read as an operator and break the query.
     */
    fun allPrefixes(query: String): String? {
        val terms = query.lowercase().replace(NON_WORD, " ").split(' ').filter { it.isNotEmpty() }.take(MAX_TERMS)
        return terms.takeIf { it.isNotEmpty() }?.joinToString(" ") { "$it*" }
    }

    /** Keywords of a natural-language question, OR-ed, for retrieval. */
    fun keywords(query: String): List<String> =
        query.lowercase().replace(NON_WORD, " ").split(' ').filter { it.length > 2 && it !in STOP }.distinct().take(MAX_TERMS)

    fun anyOf(terms: List<String>): String? = terms.takeIf { it.isNotEmpty() }?.joinToString(" OR ") { "$it*" }
}
