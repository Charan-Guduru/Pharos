package com.vnrvjiet.attendancemonitor.ui.screens.timetable

internal data class SavedScanAlias(val subjectId: Long, val subjectCode: String)

internal class ScreenshotSubjectMatcher(
    private val subjects: List<ScanSubject>,
    private val aliases: Map<String, SavedScanAlias> = emptyMap()
) {
    fun suggest(text: String): ScanSuggestion {
        val key = scannedSubjectKey(text)
        if (key in breaks) {
            val name = if (key.contains("LUNCH")) "Lunch" else text.trim()
            return ScanSuggestion(ScanAssignment.Event(name), explanation = "Recognized break")
        }
        aliases[key]?.let { alias ->
            subjects.singleOrNull { it.id == alias.subjectId && it.code == alias.subjectCode }?.let {
                return ScanSuggestion(ScanAssignment.Subject(it.id), listOf(it), explanation = "Saved alias")
            }
        }

        val alternatives = text.split(alternativeSeparator).map(String::trim).filter(String::isNotEmpty)
        if (alternatives.size > 1) {
            val candidates = alternatives.flatMap { ranked(it).map { match -> match.first } }.distinctBy { it.id }
            return ScanSuggestion(candidates = candidates, eventSuggested = hasActivity(key),
                explanation = "Alternatives in one cell. Choose the applicable subject or event.")
        }

        val ranked = ranked(text)
        val score = ranked.firstOrNull()?.second
        val candidates = ranked.map { it.first }
        val best = candidates.take(ranked.count { it.second == score })
        val automatic = best.singleOrNull()?.takeIf { score != null && score >= ACRONYM }
        return ScanSuggestion(
            automatic = automatic?.let { ScanAssignment.Subject(it.id) },
            candidates = candidates,
            eventSuggested = automatic == null && hasActivity(key),
            explanation = when {
                automatic != null && score == CODE -> "Exact subject code"
                automatic != null && score == NAME -> "Exact subject name"
                automatic != null -> "Unique catalogue abbreviation"
                best.size > 1 -> "Several catalogue matches"
                candidates.isNotEmpty() -> "Possible match. Confirm before import."
                hasActivity(key) -> "Possible schedule-only activity"
                else -> "No reliable catalogue match"
            }
        )
    }

    private fun ranked(text: String): List<Pair<ScanSubject, Int>> {
        val key = scannedSubjectKey(text)
        if (key.isEmpty()) return emptyList()
        val compact = key.replace(" ", "")
        val qualifier = trailingQualifier.matchEntire(text.trim())
        val alternateName = qualifier?.let {
            val base = scannedSubjectKey(it.groupValues[1])
            val shortName = scannedSubjectKey(it.groupValues[2]).replace(" ", "")
            base.replace(" ", "").takeIf { shortName in abbreviations(base) }
        }
        val exactKeys = setOfNotNull(compact, alternateName)
        return subjects.mapNotNull { subject ->
            val code = scannedSubjectKey(subject.code).replace(" ", "")
            val names = listOf(subject.name, subject.originalName).map(::scannedSubjectKey).filter(String::isNotEmpty)
            val nameKeys = names.map { it.replace(" ", "") }
            val acronymKeys = names.flatMap(::abbreviations)
            val score = when {
                compact == code -> CODE
                nameKeys.any { it in exactKeys } -> NAME
                compact in acronymKeys -> ACRONYM
                compact.length >= 5 && nameKeys.any { isOneEditAway(compact, it) } -> FUZZY
                else -> return@mapNotNull null
            }
            subject to score
        }.sortedWith(compareByDescending<Pair<ScanSubject, Int>> { it.second }.thenBy { it.first.name }.thenBy { it.first.code })
    }

    private fun abbreviations(name: String): List<String> {
        val words = name.split(' ').filter(String::isNotEmpty)
        if (words.size < 2) return emptyList()
        return listOf(words, words.filterNot { it in connectors }).map { parts ->
            parts.joinToString("") { word ->
                if (word in romanNumerals || word.all(Char::isDigit)) word else word.take(1)
            }
        }.filter { it.length >= 2 } + if (words.last() in labSuffixes && words.size >= 3) {
            abbreviations(words.dropLast(1).joinToString(" ")).map { it + "LAB" }
        } else emptyList()
    }

    private fun isOneEditAway(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        if (a.length == b.length) return a.indices.count { a[it] != b[it] } == 1
        val (shorter, longer) = if (a.length < b.length) a to b else b to a
        val common = shorter.indices.firstOrNull { shorter[it] != longer[it] } ?: shorter.length
        return shorter.substring(common) == longer.substring(common + 1)
    }

    private fun hasActivity(key: String) = key.split(' ').any { it in activities }

    private companion object {
        const val CODE = 4
        const val NAME = 3
        const val ACRONYM = 2
        const val FUZZY = 1
        val alternativeSeparator = Regex("""\s*(?:/|\bor\b)\s*""", RegexOption.IGNORE_CASE)
        val breaks = setOf("LUNCH", "L U N C H", "LUNCH BREAK", "BREAK", "TEA BREAK", "RECESS")
        val trailingQualifier = Regex("""(.+?)\s*\(([^)]+)\)""")
        val labSuffixes = setOf("LAB", "LABORATORY", "PRACTICAL")
        val activities = setOf("INTERNSHIP", "SPORTS", "LIBRARY", "ECA", "CCA", "ACTIVITY", "ASSEMBLY")
        val connectors = setOf("AND", "OF", "THE", "TO", "IN", "FOR")
        val romanNumerals = setOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X")
    }
}
