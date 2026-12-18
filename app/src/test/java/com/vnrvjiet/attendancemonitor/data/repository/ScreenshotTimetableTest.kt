package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.ui.screens.timetable.*
import org.junit.Assert.*
import org.junit.Test

class ScreenshotTimetableTest {
    @Test
    fun timeHeadersRecognizeDotsSplitMeridiemsAndNoon() {
        val formats = mapOf(
            "Period 1\n10.00 A. M.\n11.00 AM" to (600 to 660),
            "10:00 - 11:00" to (600 to 660),
            "11:00 AM – 12:00 PM" to (660 to 720),
            "11.00 - 12.00 PM" to (660 to 720),
            "12.00 PM\n01.00 P M" to (720 to 780),
            "01.00 PM - 01.40 PM" to (780 to 820),
            "01.40 PM   02.40 PM" to (820 to 880),
            "15.4O - 16:40" to (940 to 1000),
            "12:00 AM–01:00 AM" to (0 to 60)
        )
        for ((raw, range) in formats) {
            val result = ScreenshotTimeHeaders.parse(raw)
            assertEquals(raw, range, result.start to result.end)
            assertTrue(result.valid)
        }
        assertFalse(ScreenshotTimeHeaders.parse("Period 4").valid)
        assertFalse(ScreenshotTimeHeaders.parse("10.00 AM").valid)
        assertFalse(ScreenshotTimeHeaders.parse("11:00 AM to 10:00 AM").valid)
        assertNull(ScreenshotTimeHeaders.parseSingle("Period 3"))
        assertEquals(880, ScreenshotTimeHeaders.parseSingle("14:40"))
    }

    @Test
    fun gridMapsUnequalColumnsAndReconstructsHorizontalAndVerticalMerges() {
        val edges = listOf(0.2, 0.39, 0.57, 0.69, 0.95)
        val y = listOf(0.32, 0.55, 0.78)
        val words = listOf(
            word("Monday", .09, .43, 0), word("Tuesday", .092, .65, 1),
            word("08.30 AM", .30, .18, 2), word("09.50 AM", .30, .25, 3),
            word("09.50 AM", .48, .18, 4), word("11.10 AM", .48, .25, 5),
            word("11.10 AM", .63, .18, 6), word("11.35 AM", .63, .25, 7),
            word("11.35 AM", .80, .18, 8), word("01.20 PM", .80, .25, 9),
            word("Combined seminar", .42, .43, 10),
            word("DS", .30, .65, 11), word("OS", .48, .65, 12),
            word("WT", .80, .43, 13), word("MLA", .80, .65, 14)
        ) + listOf("L", "U", "N", "C", "H").mapIndexed { index, text ->
            word(text, .63, .37 + .074 * index, 20 + index, halfWidth = .01)
        }
        val grid = ScanGrid(
            listOf(ScanRule(.14, .035, .95), ScanRule(y[0], .035, .95),
                ScanRule(y[1], .035, edges[2]), ScanRule(y[1], edges[3], .95), ScanRule(y[2], .035, .95)),
            edges.map { edge -> ScanRule(edge, .14, if (edge == edges[1]) .32 else .78) } +
                ScanRule(edges[1], .55, .78)
        )
        val result = ScreenshotTableParser.reconstruct(words, grid)
        assertEquals(listOf(1, 2), result.days)
        assertEquals(listOf(510 to 590, 590 to 670, 670 to 695, 695 to 800), result.columns.map { it.start to it.end })
        assertEquals(7, result.entries.size)
        val merged = result.entries.single { it.text == "Combined seminar" }
        assertEquals(510 to 670, result.time(merged).let { it.start to it.end })
        assertEquals(listOf(1, 2), result.entries.filter { it.text == "Lunch" }.map { it.day })
        assertTrue(result.entries.filter { it.text == "Lunch" }.all { result.time(it).let { time -> time.start == 670 && time.end == 695 } })
        assertEquals(695, result.time(result.entries.single { it.text == "MLA" }).start)
    }

    @Test
    fun missingRuledHeaderRemainsUnresolvedAndCorrectionPropagates() {
        val words = listOf(word("Monday", .09, .44, 1), word("Wednesday", .10, .65, 2),
            word("10:00 - 11:00", .35, .23, 3), word("WT", .35, .44, 4), word("DE", .7, .44, 5),
            word("MLA", .35, .65, 6), word("DE", .7, .65, 7))
        val grid = ScanGrid(listOf(.15, .32, .55, .78).map { ScanRule(it, .03, .9) },
            listOf(.20, .53, .90).map { ScanRule(it, .15, .78) })
        val result = ScreenshotTableParser.reconstruct(words, grid)
        assertEquals(2, result.columns.size)
        assertTrue(result.columns.first().valid)
        assertFalse(result.columns.last().valid)
        val target = result.entries.filter { it.text == "DE" }
        assertEquals(2, target.size)
        assertTrue(target.none { result.time(it).valid })
        val corrected = result.copy(columns = listOf(result.columns.first(), ScannedColumn(685, 740, "")))
        assertTrue(target.all { corrected.time(it).let { time -> time.start == 685 && time.end == 740 } })
    }

    @Test
    fun borderlessTimetableAndUnknownImageNeverGetDefaultClockValues() {
        val words = listOf(word("Tuesday", .09, .44, 0), word("Thursday", .09, .65, 1),
            word("13:15 - 14:05", .35, .22, 2), word("14:05 - 15:20", .70, .22, 3),
            word("WT", .35, .44, 4), word("DE", .70, .44, 5),
            word("DE", .35, .65, 6), word("WT", .70, .65, 7))
        val borderless = ScanGrid(emptyList(), emptyList())
        val result = ScreenshotTableParser.reconstruct(words, borderless)
        assertEquals(listOf(2, 4), result.days)
        assertEquals(4, result.entries.size)
        assertEquals(listOf(795, 845), result.columns.map { it.start })
        val missing = ScreenshotTableParser.reconstruct(words.filterNot { ':' in it.text }, borderless)
        assertTrue(missing.entries.isNotEmpty())
        assertTrue(missing.entries.none { missing.time(it).valid })
        assertTrue(ScreenshotTableParser.reconstruct(emptyList(), borderless).entries.isEmpty())
    }

    @Test
    fun resolverUsesCatalogueAcronymsElectivesAndDistinctLabAlternatives() {
        val matcher = ScreenshotSubjectMatcher(subjects)
        assertEquals(ScanAssignment.Subject(1), matcher.suggest("W.T.").automatic)
        assertEquals(ScanAssignment.Subject(2), matcher.suggest("MLA").automatic)
        assertEquals(ScanAssignment.Subject(3), matcher.suggest("OE-I").automatic)
        assertEquals(ScanAssignment.Subject(4), matcher.suggest("Ancient Wisdom (AW)").automatic)
        assertEquals(ScanAssignment.Subject(5), matcher.suggest("Internship").automatic)
        assertEquals(ScanAssignment.Event("Lunch"), matcher.suggest("L U N C H").automatic)
        assertTrue(matcher.suggest("Sports/ECA/CCA/Library").eventSuggested)
        val alternatives = matcher.suggest("DE&ML LAB / WT LAB")
        assertNull(alternatives.automatic)
        assertEquals(setOf(6L, 7L), alternatives.candidates.map { it.id }.toSet())
        assertNull(matcher.suggest("PE-II").automatic)
    }

    @Test
    fun ambiguousAcronymsFuzzyCandidatesAndStaleAliasesRequireReview() {
        val shared = ScanSubject(9, "C09", "Writing Techniques", "Writing Techniques", true)
        val matcher = ScreenshotSubjectMatcher(subjects + shared, mapOf("OLD" to SavedScanAlias(1, "ARCHIVED")))
        assertNull(matcher.suggest("WT").automatic)
        assertEquals(2, matcher.suggest("WT").candidates.size)
        assertNull(matcher.suggest("OLD").automatic)
        val fuzzy = matcher.suggest("Web Technolog")
        assertNull(fuzzy.automatic)
        assertEquals(1L, fuzzy.candidates.single().id)
        val saved = ScreenshotSubjectMatcher(subjects + shared, mapOf("WT" to SavedScanAlias(1, "C01")))
        assertEquals(ScanAssignment.Subject(1), saved.suggest("WT").automatic)
    }

    @Test
    fun globalMappingsApplyAcrossDraftButIndividualOverridesAndOverlapStayIndependent() {
        val wtMonday = DraftTimetableEntry(1, "W.T.", 0)
        val wtFriday = DraftTimetableEntry(5, "W.T.", 0)
        val event = DraftTimetableEntry(1, "Library", 1, override = ScanAssignment.Event("Reading"))
        val draft = ScreenshotDraft(6, ScanTable(listOf(1, 5),
            listOf(ScannedColumn(600, 660, ""), ScannedColumn(660, 700, "")), listOf(wtMonday, wtFriday, event)),
            subjects, emptyMap(), mapOf(wtMonday.key to ScanAssignment.Subject(1)))
        assertEquals(2, draft.mappingGroups().getValue(wtMonday.key).size)
        assertEquals(2, draft.entities()!!.count { it.subjectId == 1L && it.isAttendanceTracked })
        assertNull(draft.entities()!!.single { it.customName == "Reading" }.subjectId)
        val override = draft.copy(table = draft.table.copy(entries = listOf(
            wtMonday, wtFriday.copy(override = ScanAssignment.Subject(8)), event
        )))
        assertFalse(override.entities()!!.single { it.dayOfWeek == 5 }.isAttendanceTracked)
        assertNull(draft.copy(table = draft.table.copy(entries = draft.table.entries + wtMonday.copy(id = "duplicate"))).entities())
        val ignored = draft.copy(confirmed = mapOf(wtMonday.key to ScanAssignment.Ignore))
        assertEquals("Reading", ignored.entities()!!.single().customName)
    }

    private fun word(text: String, x: Double, y: Double, line: Int, halfWidth: Double = .052) =
        ScanWord(text, ScanBox(x - halfWidth, y - .016, x + halfWidth, y + .016), line)

    private val subjects = listOf(
        ScanSubject(1, "C01", "Web Technology", "Web Technology", true),
        ScanSubject(2, "C02", "Machine Learning Algorithms", "Machine Learning Algorithms", true),
        ScanSubject(3, "C03", "Open Elective I", "Open Elective I", true),
        ScanSubject(4, "C04", "Ancient Wisdom", "Ancient Wisdom", true),
        ScanSubject(5, "C05", "Internship", "Internship", true),
        ScanSubject(6, "C06", "DE&ML Laboratory", "DE&ML LAB", true),
        ScanSubject(7, "C07", "Web Technology Laboratory", "WT LAB", true),
        ScanSubject(8, "C08", "Library", "Library", false)
    )
}
