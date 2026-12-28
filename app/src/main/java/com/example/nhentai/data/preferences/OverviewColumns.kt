package com.example.nhentai.data.preferences

/** A larger column count means a smaller tile. The first level borders full-page reading. */
internal object OverviewColumns {
    val choices = 2..16
    val defaults = listOf(4, 5, 8, 16)

    fun normalize(values: Collection<Int>): List<Int> =
        values.filter { it in choices }.distinct().sorted().ifEmpty { defaults }
}
