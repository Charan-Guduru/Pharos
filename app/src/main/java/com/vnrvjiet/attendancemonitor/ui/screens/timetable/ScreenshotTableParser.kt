package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import kotlin.math.abs

internal object ScreenshotTimeHeaders {
    // A period number has no minute separator. A letter O is accepted only inside the minute field.
    private val clock = Regex("""(?i)(?<![\p{L}\d])(\d{1,2})\s*[:.]\s*([0-5O][0-9O])\s*(?:([AP])\s*\.?\s*M\.?)?(?![\p{L}\d])""")

    fun containsClock(text: String) = clock.containsMatchIn(text)
    fun parseSingle(text: String): Int? = clock.matchEntire(text.trim())?.let(::token)?.onClock()

    private data class Token(val hour: Int, val minute: Int, val marker: String) {
        fun onClock(): Int? = when {
            marker.isEmpty() && hour in 0..23 -> hour * 60 + minute
            marker.isNotEmpty() && hour in 1..12 -> (hour % 12) * 60 + minute + if (marker == "P") 720 else 0
            else -> null
        }

        fun alternatives(): List<Int> = if (marker.isEmpty() && hour in 1..12) {
            listOf((hour % 12) * 60 + minute, (hour % 12) * 60 + minute + 720)
        } else listOfNotNull(onClock())
    }

    private fun token(match: MatchResult): Token = Token(
        match.groupValues[1].toInt(), match.groupValues[2].uppercase().replace('O', '0').toInt(),
        match.groupValues[3].uppercase()
    )

    fun parse(text: String): ScannedColumn {
        val tokens = clock.findAll(text).map(::token).toList()
        if (tokens.size > 2 || tokens.isEmpty()) return ScannedColumn(null, null, text)
        val first = tokens.first()
        val second = tokens.getOrNull(1)
        val start = first.onClock()
        val end = second?.onClock()
        if (second == null) return ScannedColumn(start, null, text)
        // One printed meridiem can disambiguate the other endpoint within the same half-day interval.
        if (first.marker.isEmpty() != second.marker.isEmpty()) {
            val range = first.alternatives().flatMap { a ->
                second.alternatives().mapNotNull { b -> (a to b).takeIf { b - a in 1..720 } }
            }.singleOrNull()
            if (range != null) return ScannedColumn(range.first, range.second, text)
        }
        return ScannedColumn(start, end, text)
    }
}

internal object ScreenshotTableParser {
    private val dayNames = listOf(
        setOf("MON", "MONDAY"), setOf("TUE", "TUES", "TUESDAY"), setOf("WED", "WEDS", "WEDNESDAY"),
        setOf("THU", "THUR", "THURS", "THURSDAY"), setOf("FRI", "FRIDAY"), setOf("SAT", "SATURDAY")
    )

    private data class Row(val day: Int, val word: ScanWord, val top: Double, val bottom: Double) {
        val height get() = bottom - top
    }
    private data class Lane(val left: Double, val right: Double) {
        val width get() = right - left
    }
    private data class Position(val row: Int, val column: Int)
    private val ordinalLabel = Regex("[A-Z]{2,6} (?=[I1]*I)[I1]{1,3}")

    fun reconstruct(words: List<ScanWord>, grid: ScanGrid, recovered: Map<String, String> = emptyMap()): ScanTable {
        val clean = words.filter { it.text.any(Char::isLetterOrDigit) ||
            it.text.trim() in setOf("/", "&", "-", "–", "—", "(", ")", ".", ":") }
        val anchors = dayAnchors(clean)
        if (anchors.isEmpty()) {
            return ScanTable(emptyList(), emptyList(), emptyList(),
                listOf("Weekday labels could not be located. Choose a clearer crop or add missing periods manually."))
        }

        val dayRight = anchors.maxOf { it.second.box.right }
        val textHeight = median(clean.map { it.box.height }).coerceAtLeast(0.008)
        val across = grid.horizontal.filter { it.to > dayRight && it.to - it.from > 0.32 }
        val rows = findRows(anchors, across, textHeight)
        val rowHeight = median(rows.map { it.height })
        val headerBottom = rows.first().top
        val headerWords = clean.filter { it.box.x > dayRight && it.box.y < headerBottom &&
            it.box.y > headerBottom - rowHeight * 3 }
        val bodyWords = clean.filter { it.box.x > dayRight && it.box.y >= headerBottom && it.box.y <= rows.last().bottom }
        val columnEdges = ruledEdges(grid, across, headerWords, rows, dayRight, textHeight)
        val bordered = columnEdges.size >= 2
        val edges = if (bordered) columnEdges else textEdges(headerWords, bodyWords, dayRight, textHeight)
        val lanes = edges.zipWithNext(::Lane)
        if (lanes.isEmpty()) {
            return ScanTable(rows.map { it.day }, emptyList(), emptyList(),
                listOf("Time columns could not be located. Choose a crop that includes the header or add periods manually."))
        }

        val columns = lanes.map { lane ->
            ScreenshotTimeHeaders.parse(readText(headerWords.filter { it.box.x in lane.left..<lane.right }))
        }
        val cells = Array(rows.size) { Array(lanes.size) { mutableListOf<ScanWord>() } }
        val outside = mutableListOf<ScanWord>()
        for (word in bodyWords) {
            val row = rows.indexOfFirst { word.box.y in it.top..<it.bottom }
            val column = lanes.indexOfFirst { word.box.x in it.left..<it.right }
            if (row != -1 && column != -1) cells[row][column].add(word)
            else if (word.text.any(Char::isLetter)) outside.add(word)
        }

        val groups = if (bordered) mergeRegions(rows, lanes, grid) else
            rows.indices.flatMap { row -> lanes.indices.map { column -> listOf(Position(row, column)) } }
        val entries = mutableListOf<DraftTimetableEntry>()
        val repairZones = mutableListOf<CellRepair>()
        for (group in groups) {
            val groupedWords = group.flatMap { cells[it.row][it.column] }
            val recognized = readText(groupedWords)
            val top = group.minOf { it.row }
            val bottom = group.maxOf { it.row }
            val left = group.minOf { it.column }
            val right = group.maxOf { it.column }
            val rectangular = group.size == (bottom - top + 1) * (right - left + 1)
            val repairKey = "$top:$bottom:$left:$right"
            val bounds = ScanBox(lanes[left].left, rows[top].top, lanes[right].right, rows[bottom].bottom)
            val label = recovered[repairKey] ?: recognized
            val key = scannedSubjectKey(label)
            val isLunch = key.replace(" ", "") in setOf("LUNCH", "LUNCHBREAK")
            if (bordered && rectangular && !isLunch && left == right && bottom - top >= 2) {
                repairZones.add(CellRepair(repairKey, bounds, recognized, CellRepairKind.StackedText))
            } else if (top == bottom && ordinalLabel.matches(key)) {
                repairZones.add(CellRepair(repairKey, bounds, recognized, CellRepairKind.RomanSuffix))
            }
            if (label.none(Char::isLetterOrDigit)) continue
            val nearUncertainBoundary = if (!bordered) {
                groupedWords.any { it.box.left < lanes[left].left || it.box.right > lanes[right].right } ||
                    (left > 0 && cells[top][left - 1].isEmpty()) ||
                    (right < lanes.lastIndex && cells[top][right + 1].isEmpty())
            } else {
                val row = rows[top]
                // A partly visible interior separator calls for a targeted timing review.
                listOf(left.takeIf { it > 0 }, (right + 1).takeIf { it < lanes.size }).filterNotNull().any { column ->
                    coverage(grid.vertical, lanes[column].left, row.top, row.bottom) < 0.58
                }
            }
            if (!rectangular || (top != bottom && !isLunch)) {
                // Keep the text visible, but require explicit bounds instead of duplicating an ambiguous cell.
                entries.add(DraftTimetableEntry(rows[top].day, label, left, right, confirmSpan = true,
                    sourceText = recognized.ifBlank { label }))
            } else {
                for (row in top..bottom) {
                    entries.add(DraftTimetableEntry(rows[row].day, if (isLunch) "Lunch" else label,
                        left, right, confirmSpan = nearUncertainBoundary, sourceText = recognized.ifBlank { label }))
                }
            }
        }
        val notes = buildList {
            if (!bordered) add("Column positions follow text alignment. Check timings where cell borders are missing.")
            if (columns.any { !it.valid }) add("Correct incomplete headers once to update every linked period.")
            if (entries.isEmpty()) add("No period text could be assigned. Choose a clearer image or add periods manually.")
            if (repairZones.any { it.kind == CellRepairKind.StackedText && it.text.isBlank() }) {
                add("A vertically merged area had no readable label. Check the source and add any missing period.")
            }
            val fragments = outside.groupBy { it.line }.values.map(::readText).filter(String::isNotBlank)
            if (fragments.isNotEmpty()) add("Unplaced scan text: ${fragments.take(12).joinToString(" · ")}")
        }
        return ScanTable(rows.map { it.day }, columns, entries, notes, repairZones)
    }

    private fun dayAnchors(words: List<ScanWord>): List<Pair<Int, ScanWord>> {
        val candidates = words.mapNotNull { word ->
            val key = scannedSubjectKey(word.text).replace(" ", "")
            val index = dayNames.indexOfFirst { key in it }
            if (index >= 0) index + 1 to word else null
        }
        val anchor = candidates.maxWithOrNull(compareBy<Pair<Int, ScanWord>> { (_, candidate) ->
            candidates.filter { (_, other) -> abs(other.box.left - candidate.box.left) <
                maxOf(0.018, candidate.box.height * 1.2) }.map { it.first }.distinct().size
        }.thenBy { -it.second.box.left }) ?: return emptyList()
        return candidates.filter { (_, word) ->
            abs(word.box.left - anchor.second.box.left) < maxOf(0.018, anchor.second.box.height * 1.2)
        }.sortedBy { it.second.box.y }.distinctBy { it.first }
    }

    private fun findRows(anchors: List<Pair<Int, ScanWord>>, rules: List<ScanRule>, height: Double): List<Row> {
        val spacing = if (anchors.size >= 2) median(anchors.zipWithNext { a, b -> b.second.box.y - a.second.box.y })
            else height * 3
        return anchors.mapIndexed { index, (day, word) ->
            val above = anchors.getOrNull(index - 1)?.second?.box?.y
            val below = anchors.getOrNull(index + 1)?.second?.box?.y
            val topRule = rules.filter { it.at < word.box.top && it.at > (above ?: (word.box.y - spacing)) }.maxOfOrNull { it.at }
            val bottomRule = rules.filter { it.at > word.box.bottom && it.at < (below ?: (word.box.y + spacing)) }.minOfOrNull { it.at }
            Row(day, word, topRule ?: (above?.let { (it + word.box.y) / 2 } ?: (word.box.y - spacing / 2)).coerceAtLeast(0.0),
                bottomRule ?: (below?.let { (it + word.box.y) / 2 } ?: (word.box.y + spacing / 2)).coerceAtMost(1.0))
        }
    }

    private fun ruledEdges(
        grid: ScanGrid, horizontals: List<ScanRule>, header: List<ScanWord>, rows: List<Row>,
        dayRight: Double, height: Double
    ): List<Double> {
        val first = rows.first()
        val rowEdges = horizontals.filter { rule -> abs(first.top - rule.at) < 0.008 ||
            rows.any { abs(it.bottom - rule.at) < 0.008 } }
        val end = rowEdges.maxOfOrNull { it.to } ?: return emptyList()
        val headerEnd = first.top
        val headerStart = header.filter { ScreenshotTimeHeaders.containsClock(it.text) }.minOfOrNull { it.box.top }
            ?: (headerEnd - first.height)
        val probeTop = minOf(headerStart - height * 0.4, headerEnd - height)
        val separators = groupPositions(grid.vertical.filter { rule ->
            rule.at >= dayRight - height * 0.35 && rule.at <= end + 0.012 &&
                (intersection(rule.from, rule.to, probeTop, headerEnd) > (headerEnd - probeTop) * 0.35 ||
                    (rule.to - rule.from > first.height * 1.5 && rule.from <= headerEnd + height * 0.25))
        }.map { it.at }, 0.008)
        val supportedRightEdge = rowEdges.count { abs(it.to - end) < 0.012 } >= 2
        // A cropped frame can lack its outer vertical rule. Use the shared endpoints of row rules.
        val edges = if (supportedRightEdge && separators.isNotEmpty() && end - separators.last() > 0.025) {
            separators + end
        } else separators
        // A vertical frame alone does not establish the time grid in a multi-column header.
        if (edges.size < 2 || edges.last() - edges.first() < 0.20) return emptyList()
        val clockWords = header.filter { ScreenshotTimeHeaders.containsClock(it.text) }
        if (edges.size == 2 && groupPositions(clockWords.map { it.box.x }, height * 2).size > 2) return emptyList()
        return edges
    }

    private fun textEdges(header: List<ScanWord>, body: List<ScanWord>, dayRight: Double, height: Double): List<Double> {
        val textRuns = horizontalRuns(header, height)
        val measured = textRuns.filter { ScreenshotTimeHeaders.containsClock(readText(it)) }
            .map { (it.minOf { w -> w.box.left } + it.maxOf { w -> w.box.right }) / 2 }
        val fallback = horizontalRuns(body, height).map {
            (it.minOf { w -> w.box.left } + it.maxOf { w -> w.box.right }) / 2
        }
        val tolerance = (height * 1.8).coerceIn(0.018, 0.065)
        val fromHeaders = groupPositions(measured, tolerance)
        val inferred = groupPositions(fallback, tolerance)
        val additional = if (fromHeaders.size < 2) inferred else inferred.filter { position ->
            fromHeaders.none { abs(it - position) < tolerance * 1.7 } &&
                body.filter { abs(it.box.x - position) < tolerance }.groupBy { it.line }.size >= 2
        }
        val anchors = groupPositions(fromHeaders + additional, tolerance)
        if (anchors.isEmpty()) return emptyList()
        val right = (body.maxOfOrNull { it.box.right } ?: header.maxOf { it.box.right }).coerceAtLeast(anchors.last())
        return listOf(dayRight) + anchors.zipWithNext { left, next -> (left + next) / 2 } +
            (right + height * 0.5).coerceAtMost(1.0)
    }

    private fun horizontalRuns(words: List<ScanWord>, height: Double): List<List<ScanWord>> {
        val output = mutableListOf<List<ScanWord>>()
        for (line in words.groupBy { it.line }.values) {
            var run = mutableListOf<ScanWord>()
            for (word in line.sortedBy { it.box.x }) {
                val last = run.lastOrNull()
                if (last != null && word.box.left - last.box.right > height * 0.9) {
                    output.add(run)
                    run = mutableListOf()
                }
                run.add(word)
            }
            if (run.isNotEmpty()) output.add(run)
        }
        return output
    }

    private fun mergeRegions(rows: List<Row>, lanes: List<Lane>, grid: ScanGrid): List<List<Position>> {
        val width = lanes.size
        val parents = IntArray(rows.size * width) { it }
        fun root(index: Int): Int {
            var current = index
            while (current != parents[current]) current = parents[current]
            return current
        }
        for ((r, row) in rows.withIndex()) {
            for ((c, lane) in lanes.withIndex()) {
                val index = r * width + c
                if (c < lanes.lastIndex &&
                    coverage(grid.vertical, lane.right, row.top, row.bottom) < 0.22 &&
                    coverage(grid.horizontal, row.top, lane.left, lanes[c + 1].right) > 0.72 &&
                    coverage(grid.horizontal, row.bottom, lane.left, lanes[c + 1].right) > 0.72
                ) parents[root(index + 1)] = root(index)

                if (r < rows.lastIndex && abs(row.bottom - rows[r + 1].top) < 0.012 &&
                    coverage(grid.horizontal, row.bottom, lane.left, lane.right) < 0.22 &&
                    coverage(grid.vertical, lane.left, row.top, rows[r + 1].bottom) > 0.76 &&
                    coverage(grid.vertical, lane.right, row.top, rows[r + 1].bottom) > 0.76
                ) parents[root(index + width)] = root(index)
            }
        }
        return parents.indices.groupBy(::root).values.map { indices -> indices.map { Position(it / width, it % width) } }
    }

    private fun coverage(rules: List<ScanRule>, at: Double, from: Double, to: Double): Double {
        if (to <= from) return 0.0
        val spans = rules.filter { abs(it.at - at) < 0.007 && it.to > from && it.from < to }
            .sortedBy { it.from }
        var end = from
        var covered = 0.0
        for (rule in spans) {
            covered += intersection(rule.from, rule.to, end, to)
            end = maxOf(end, rule.to)
        }
        return covered / (to - from)
    }

    private fun intersection(a: Double, b: Double, c: Double, d: Double) =
        (minOf(b, d) - maxOf(a, c)).coerceAtLeast(0.0)

    private fun groupPositions(values: List<Double>, tolerance: Double): List<Double> {
        val groups = mutableListOf<MutableList<Double>>()
        for (value in values.sorted()) {
            val last = groups.lastOrNull()
            if (last == null || value - last.average() > tolerance) groups.add(mutableListOf(value))
            else last.add(value)
        }
        return groups.map { it.average() }
    }

    private fun readText(words: List<ScanWord>): String {
        val lines = words.groupBy { it.line }.values.sortedBy { line -> line.minOf { it.box.y } }
        return lines.joinToString(" ") { line -> line.sortedBy { it.box.x }.joinToString(" ") { it.text } }
            .replace(Regex("""\s*([/&])\s*"""), "$1").replace(Regex("""\(\s+|\s+\)""")) { it.value.trim() }.trim()
    }

    private fun median(values: List<Double>): Double = values.sorted().let { it.getOrElse(it.size / 2) { 0.025 } }
}
