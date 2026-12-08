package be.bendardenne.jellyfin.aaos.api

/** "#" (not a–z), then A–Z. */
internal val AZ_LETTERS = listOf("#") + ('A'..'Z').map { it.toString() }

/** The first letter of [sortName] if it is a–z, else "#". */
internal fun azLetter(sortName: String?): String {
    val first = sortName?.firstOrNull()?.lowercaseChar()
    return if (first != null && first in 'a'..'z') first.uppercase() else "#"
}
