package be.bendardenne.jellyfin.aaos.api

/** Decades of [years], oldest first; empty unless there are at least two. */
internal fun genreDecades(years: List<Int?>): List<Int> {
    val decades = years.filterNotNull().filter { it > 0 }.map { it / 10 * 10 }.distinct().sorted()
    return if (decades.size >= 2) decades else emptyList()
}

internal fun genreDecadeId(prefix: String, genreId: String, decade: Int) = "$prefix$genreId:$decade"

internal fun parseGenreDecadeId(prefix: String, id: String): Pair<String, Int> {
    val rest = id.removePrefix(prefix)
    return rest.substringBeforeLast(':') to rest.substringAfterLast(':').toInt()
}
