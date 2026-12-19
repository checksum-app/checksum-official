package app.dac.plugin

/**
 * The first [n] characters, never half of one. An emoji is two of Kotlin's chars, and what's left
 * when it's cut between them is no character at all: the ledger can't take it. (It counts the same
 * way, so a limit kept here is kept there too.)
 */
fun String.cut(n: Int): String = if (codePointCount(0, length) <= n) this else substring(0, offsetByCodePoints(0, maxOf(n, 0)))
