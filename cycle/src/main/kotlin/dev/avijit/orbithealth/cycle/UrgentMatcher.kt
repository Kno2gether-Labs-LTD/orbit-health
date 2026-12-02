package dev.avijit.orbithealth.cycle

import java.text.Normalizer
import java.util.Locale

/*
 * Word matching for hasUrgentPhrase(). It works on word positions, not one large regex, so the time taken grows in line
 * with the text. UrgentCheck.kt explains how entries are written.
 */

/** One normal word. [joined] is this word and the helper word after it, without an apostrophe: "temps" for "temp's". */
internal class NormalWord(val text: String, val joined: String? = null) {
    val isHelper: Boolean get() = text.startsWith("'")
}

/**
 * The one step that makes full forms, contractions and "my self" the same. Messages, entries and everyday phrases all
 * go through it, so they can't disagree.
 *
 * A contraction becomes its first word and a helper word, and so does its full form: "I'm" and "I am" are both
 * `i 'm`, and "can't", "cannot" and "can not" are all `can not`. Some endings have several meanings. "Is" and "has" are
 * both `'s`, and "had" and "would" are both `'d`, so every meaning matches. `'s` can also be a possessive, so entries
 * can skip a helper word ("my chest's tight" is also "my chest tight").
 *
 * Without an apostrophe, only words that can't be another word are split: "im", but not "ill", "well" or "were".
 */
internal object WordForms {
    private val HELPERS = mapOf(
        "am" to "'m", "is" to "'s", "has" to "'s", "are" to "'re", "have" to "'ve", "had" to "'d", "would" to "'d",
        "will" to "'ll",
    )
    private val ENDINGS = listOf("'m", "'s", "'re", "'ve", "'d", "'ll")

    /** The word before "n't", if it isn't just the rest of the word. */
    private val BEFORE_NOT = mapOf("can't" to "can", "won't" to "will", "shan't" to "shall", "ain't" to "is")

    private val NO_APOSTROPHE: Map<String, String> =
        listOf(
            "don't", "doesn't", "didn't", "can't", "couldn't", "won't", "wouldn't", "shouldn't", "isn't", "aren't",
            "wasn't", "weren't", "haven't", "hasn't", "hadn't", "mustn't", "needn't", "ain't", "shan't", "i'm", "i've",
            "i'd", "she's", "he's", "it's", "that's", "there's", "what's", "who's", "where's", "how's", "they're",
            "you're", "we've", "you've", "they've", "you'll", "they'll", "it'll", "that'll", "you'd", "they'd", "he'd",
        ).associateBy { it.replace("'", "") } + mapOf("havnt" to "haven't", "dosnt" to "doesn't", "cannot" to "can't")

    /** Words that can be followed by an ending after a space: "I m". */
    private val PRONOUNS = setOf("i", "you", "he", "she", "it", "we", "they", "that", "there", "who", "what")
    private val SPLIT_ENDINGS = setOf("m", "re", "ve", "ll", "d")

    private val SELF = mapOf(
        "my" to "my", "me" to "my", "her" to "her", "him" to "him", "his" to "him", "your" to "your", "them" to "them",
        "their" to "them", "our" to "our",
    )
    private val NOT_SELF = setOf("shelf", "sell", "serf")

    /** [words] are lower case, with straight apostrophes, from one clause. */
    fun normalise(words: List<String>): List<NormalWord> {
        val split = joinSelf(joinEndings(words).flatMap(::split))
        return split.mapIndexed { i, word ->
            val next = split.getOrNull(i + 1)
            NormalWord(word, if (next != null && next[0] == '\'' && word[0] != '\'') word + next.drop(1) else null)
        }
    }

    /** "haven t" is "haven't", and "temp s" is "temp's". */
    private fun joinEndings(words: List<String>): List<String> {
        val joined = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            val next = words.getOrNull(i + 1)
            if (next == "t" || next == "s" || (next in SPLIT_ENDINGS && words[i] in PRONOUNS)) {
                joined += words[i] + "'" + next
                i += 2
            } else {
                joined += words[i]
                i++
            }
        }
        return joined
    }

    private fun split(word: String): List<String> {
        var start = NO_APOSTROPHE[word] ?: word
        val endings = ArrayDeque<String>()
        while ('\'' in start) {
            val ending = ENDINGS.firstOrNull { start.endsWith(it) && start.length > it.length }
            if (ending != null) {
                endings.addFirst(ending)
                start = start.dropLast(ending.length)
            } else if (start in BEFORE_NOT || (start.endsWith("n't") && start.length > 3)) {
                endings.addFirst("not")
                start = BEFORE_NOT[start] ?: start.dropLast(3)
            } else {
                break
            }
        }
        val first = start.replace("'", "")
        return (listOf(HELPERS[first] ?: first) + endings).filter { it.isNotEmpty() }
    }

    /** "my self" is "myself". The second word can have one mistake, but "my shelf" isn't "myself". */
    private fun joinSelf(words: List<String>): List<String> {
        val joined = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            val owner = SELF[words[i]]
            val next = words.getOrNull(i + 1)
            val self = when {
                owner == null || next == null -> null
                next == "self" || next == "selves" -> next
                next !in NOT_SELF && isOneMistake(next, "self") -> "self"
                else -> null
            }
            joined += if (self != null) owner + self else words[i]
            i += if (self != null) 2 else 1
        }
        return joined
    }
}

/**
 * Text as normal words. Each position has every way to read that word: as typed, joined to the helper after it, and
 * with a misspelling corrected. A null position has an everyday meaning and never matches. [endsClause] is true
 * for the last word before punctuation.
 */
internal class Words(
    private val readings: List<Set<String>?>,
    private val normal: List<NormalWord>,
    private val endsClause: List<Boolean>,
) {
    val size: Int get() = readings.size

    /**
     * How many words come before each position, for measuring distance. A helper, or a word like "do" in "do not", is
     * free, so full forms don't push words apart. Two in a row are never both free, so any distance covers a limited
     * number of positions.
     */
    private val place = IntArray(size + 1).also { place ->
        var previousFree = false
        for (i in 0 until size) {
            val beforeNot = normal[i].text in BEFORE_NOT && i + 1 < size && normal[i + 1].text == "not"
            val free = !previousFree && (normal[i].isHelper || beforeNot)
            place[i + 1] = place[i] + if (free) 0 else 1
            previousFree = free
        }
    }

    operator fun get(position: Int): Set<String>? = readings[position]

    /** The word itself, even in an everyday phrase. Empty if there's no such position. */
    fun text(position: Int): String = normal.getOrNull(position)?.text.orEmpty()

    fun isHelper(position: Int): Boolean = position in normal.indices && normal[position].isHelper

    fun startsClause(position: Int): Boolean = position == 0 || endsClause[position - 1]

    fun endsClause(position: Int): Boolean = endsClause[position]

    /** The same words, but those at [positions] never match. */
    fun without(positions: Set<Int>): Words {
        if (positions.isEmpty()) return this
        return Words(readings.mapIndexed { i, reading -> reading.takeIf { i !in positions } }, normal, endsClause)
    }

    /** Whether each of [groups] matches different words, all within [within] words in a row. */
    fun hasNear(groups: List<Entries>, within: Int): Boolean {
        val ends = groups.map { group -> group.matchEnds(this) ?: return false }
        val used = ArrayList<IntRange>(groups.size)
        val reach = 2 * within + 1 // at most every other position is free

        fun find(group: Int, from: Int, to: Int): Boolean {
            if (group == groups.size) return true
            val first = if (group == 0) 0 else maxOf(0, to - reach)
            val last = if (group == 0) size - 1 else minOf(size - 1, from + reach)
            for (start in first..last) {
                val end = ends[group][start]
                if (end == 0 || used.any { start <= it.last && it.first < end }) continue
                val newFrom = if (group == 0) start else minOf(from, start)
                val newTo = if (group == 0) end else maxOf(to, end)
                if (place[newTo] - place[newFrom] > within) continue
                used += start until end
                if (find(group + 1, newFrom, newTo)) return true
                used.removeAt(used.lastIndex)
            }
            return false
        }
        return find(0, 0, 0)
    }

    /**
     * Whether [then] starts within [within] words after [first], in that order. "Help me hit my goal" isn't "hit me".
     * Helpers are free, so "he's" reaches as far as "he".
     */
    fun hasNext(first: Entries, then: Entries, within: Int): Boolean = (0 until size).any { start ->
        val end = first.matchEnd(this, start)
        end != 0 && (end until size).asSequence().takeWhile { place[it] - place[end] < within }.any { then.matchEnd(this, it) != 0 }
    }

    private companion object {
        val BEFORE_NOT = setOf("do", "does", "did", "can", "could", "should", "must", "was", "were", "shall", "need")
    }
}

/** How a number in digits can also be read: any number, and 3 or more (or over two digits, like "000" in "1,000"). */
internal const val ANY_NUMBER = "#number"
internal const val MANY = "#many"

/** A list of words and phrases to look for, grouped by first letter so only a few are checked for each word. */
internal class Entries(entries: List<String>) {
    private class Entry(val words: List<String>, val wholeWord: Boolean)

    private val byFirstLetter = entries.distinct().map(::entry).groupBy { it.words.first().first() }

    private fun entry(text: String): Entry {
        val written = text.trim().split(' ')
        val words = WordForms.normalise(written).map { it.text }
        // A word changed by normalising is whole: "dont" mustn't find "do notifications".
        return Entry(words, wholeWord = text.endsWith(' ') || words.last() != written.last())
    }

    fun matchesAny(words: Words): Boolean = (0 until words.size).any { matchEnd(words, it) != 0 }

    /**
     * For each start position, where the shortest match ends (not included), or 0 for no match. Null if nothing
     * matches. Only the shortest match is kept: it fits and avoids overlaps whenever a longer one would.
     */
    fun matchEnds(words: Words): IntArray? =
        IntArray(words.size) { matchEnd(words, it) }.takeIf { ends -> ends.any { it != 0 } }

    fun matchEnd(words: Words, start: Int): Int {
        val readings = words[start] ?: return 0
        val letters = readings.mapTo(HashSet()) { it.first() }
        var shortest = 0
        for (letter in letters) {
            for (entry in byFirstLetter[letter].orEmpty()) {
                val end = matchEnd(entry, 0, words, start)
                if (end != 0 && (shortest == 0 || end < shortest)) shortest = end
            }
        }
        return shortest
    }

    /** Where [entry] ends if its word [i] is at [position], or 0. One helper can be skipped between its words. */
    private fun matchEnd(entry: Entry, i: Int, words: Words, position: Int): Int {
        if (position >= words.size) return 0
        val readings = words[position] ?: return 0
        val wanted = entry.words[i]
        if (i == entry.words.lastIndex) {
            val matches = wanted in readings || (!entry.wholeWord && readings.any { it.startsWith(wanted) })
            return if (matches) position + 1 else 0
        }
        if (wanted !in readings) return 0
        val end = matchEnd(entry, i + 1, words, position + 1)
        return if (end != 0 || !words.isHelper(position + 1)) end else matchEnd(entry, i + 1, words, position + 2)
    }
}

/**
 * Turns text into [Words]. A word that's one mistake from a word in [typoTargets] is also read as that word, unless it's
 * in [realWords].
 */
internal class WordReader(private val typoTargets: List<String>, private val realWords: Set<String>) {
    private val targets = typoTargets.groupBy { it.first() }

    fun read(text: String): Words {
        val normal = ArrayList<NormalWord>()
        val endsClause = ArrayList<Boolean>()
        val plain = Normalizer.normalize(text.replace(APOSTROPHE, "'").replace(INVISIBLE, ""), Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace(JOINED_NUMBER, " ")
        for (clause in plain.split(CLAUSE_END)) {
            val words = clause.split(NOT_WORD).map { it.trim('\'') }.filter { it.isNotEmpty() }
            for (word in WordForms.normalise(words)) {
                normal += word
                endsClause += false
            }
            if (endsClause.isNotEmpty()) endsClause[endsClause.lastIndex] = true
        }
        val cache = HashMap<Pair<String, String?>, Set<String>>()
        val readings = normal.map { word -> cache.getOrPut(word.text to word.joined) { readingsOf(word) } }
        return Words(readings, normal, endsClause)
    }

    private fun readingsOf(word: NormalWord): Set<String> {
        if (word.isHelper) return setOf(word.text)
        val readings = LinkedHashSet<String>()
        readings += word.text
        NUMBER.matchEntire(word.text)?.destructured?.let { (digits, after) ->
            readings += ANY_NUMBER
            if (after !in NOT_AN_AMOUNT && (digits.length > 2 || digits.toInt() > 2)) readings += MANY
        }
        word.joined?.let { readings += it }
        // So "my self harm" is still found after it's joined.
        if (word.text.endsWith("self")) readings += "self"
        // "bleeeeding" is "bleeding", and "heeelp" is "help".
        for (reading in readings.toList()) {
            if (REPEATED.containsMatchIn(reading)) {
                readings += reading.replace(REPEATED, "$1$1")
                readings += reading.replace(REPEATED, "$1")
            }
        }
        for (reading in readings.toList()) {
            if (reading !in realWords && reading !in typoTargets) {
                readings += targets[reading.first()].orEmpty().filter { isOneMistake(reading, it) }
            }
        }
        return readings
    }

    private companion object {
        val APOSTROPHE = Regex("['’‘‛`´ʼʹ′＇]")
        val INVISIBLE = Regex("\\p{Cf}")
        val CLAUSE_END = Regex("[.,!?;:()\\n\\r]")
        val NOT_WORD = Regex("[^\\p{L}\\p{N}']+")

        /** "30tablets" is two words. Short endings stay, as in "30x" and "500mg". */
        val JOINED_NUMBER = Regex("(?<=\\p{Nd})(?=\\p{L}{4})")
        val NUMBER = Regex("x?(\\p{Nd}+)(\\p{L}*)")
        val NOT_AN_AMOUNT = setOf("am", "pm", "st", "nd", "rd", "th")
        val REPEATED = Regex("([a-z])\\1{2,}")
    }
}

/** One letter wrong, missing or added, or two neighbours swapped. */
internal fun isOneMistake(a: String, b: String): Boolean {
    if (a == b || a.length !in b.length - 1..b.length + 1) return false
    val same = a.commonPrefixWith(b).length
    fun restMatches(fromA: Int, fromB: Int) = same + fromA <= a.length && same + fromB <= b.length &&
        a.regionMatches(same + fromA, b, same + fromB, maxOf(a.length - same - fromA, b.length - same - fromB))
    val swapped = same + 1 < a.length && same + 1 < b.length && a[same] == b[same + 1] && a[same + 1] == b[same]
    return restMatches(1, 1) || restMatches(0, 1) || restMatches(1, 0) || (swapped && restMatches(2, 2))
}
