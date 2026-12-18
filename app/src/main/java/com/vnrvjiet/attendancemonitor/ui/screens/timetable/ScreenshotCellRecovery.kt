package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlin.math.abs
import kotlin.math.roundToInt

internal object ScreenshotCellRecovery {
    suspend fun read(
        image: Bitmap, zones: List<CellRepair>, recognizer: TextRecognizer
    ): Map<String, String> = buildMap {
        for (zone in zones.take(48)) {
            currentCoroutineContext().ensureActive()
            val region = InkRegion(image, zone.box, zone.kind)
            val text = when (zone.kind) {
                CellRepairKind.StackedText -> {
                    val reflowed = region.reflowStacked()
                    if (reflowed == null) null else {
                        val label = recognizer.process(InputImage.fromBitmap(reflowed, 0)).await().text
                            .filter(Char::isLetter).uppercase()
                        // Accept a stacked word only when every segmented glyph was recognized.
                        label.takeIf { it.length == region.glyphBands().size }
                    }
                }
                CellRepairKind.RomanSuffix -> region.correctRomanSuffix(zone.text)
            }
            if (!text.isNullOrBlank()) put(zone.key, text)
        }
    }

    private class InkRegion(private val image: Bitmap, box: ScanBox, kind: CellRepairKind) {
        private val horizontalInset = box.width * if (kind == CellRepairKind.StackedText) 0.08 else 0.035
        private val verticalInset = box.height * if (kind == CellRepairKind.StackedText) 0.018 else 0.12
        private val left = ((box.left + horizontalInset) * image.width).roundToInt().coerceIn(0, image.width - 1)
        private val top = ((box.top + verticalInset) * image.height).roundToInt().coerceIn(0, image.height - 1)
        private val width = ((box.right - horizontalInset) * image.width).roundToInt().coerceIn(left + 1, image.width) - left
        private val height = ((box.bottom - verticalInset) * image.height).roundToInt().coerceIn(top + 1, image.height) - top
        private val ink: BooleanArray

        init {
            val pixels = IntArray(width * height)
            image.getPixels(pixels, 0, width, left, top, width, height)
            val histogram = IntArray(256)
            for (i in pixels.indices) {
                val p = pixels[i]
                pixels[i] = (54 * (p ushr 16 and 255) + 183 * (p ushr 8 and 255) + 19 * (p and 255)) ushr 8
                histogram[pixels[i]]++
            }
            val background = histogram.runningFold(0, Int::plus).indexOfFirst { it >= pixels.size * 0.75 }
                .minus(1).coerceAtLeast(0)
            ink = BooleanArray(pixels.size) { pixels[it] < background * 0.78 }
        }

        fun glyphBands(): List<IntRange> = bands(height) { y ->
            (0 until width).count { x -> ink[y * width + x] } >= (width * 0.009).coerceAtLeast(1.0)
        }.filter { it.size >= height * 0.005 }

        fun reflowStacked(): Bitmap? {
            val lines = glyphBands()
            if (lines.size !in 3..12) return null
            val glyphs = lines.mapNotNull { line ->
                val xs = (0 until width).filter { x -> line.any { y -> ink[y * width + x] } }
                if (xs.isEmpty()) null else Rect(xs.first(), line.first, xs.last() + 1, line.last + 1)
            }
            if (glyphs.size != lines.size || glyphs.any { it.width() > it.height() * 1.55 }) return null
            val medianCenter = glyphs.map { it.exactCenterX() }.sorted()[glyphs.size / 2]
            val medianHeight = glyphs.map { it.height() }.sorted()[glyphs.size / 2]
            if (glyphs.any { abs(it.exactCenterX() - medianCenter) > medianHeight * 0.55 }) return null

            val glyphHeight = (medianHeight * 1.8).roundToInt().coerceIn(30, 70)
            val gap = (glyphHeight * 0.14).roundToInt()
            val widths = glyphs.map { (it.width().toDouble() * glyphHeight / it.height()).roundToInt() }
            val output = Bitmap.createBitmap(widths.sum() + gap * (glyphs.size - 1) + glyphHeight * 2,
                glyphHeight * 3, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            var x = glyphHeight
            for ((i, glyph) in glyphs.withIndex()) {
                val source = Rect(glyph.left + left, glyph.top + top, glyph.right + left, glyph.bottom + top)
                canvas.drawBitmap(image, source, Rect(x, glyphHeight, x + widths[i], glyphHeight * 2), paint)
                x += widths[i] + gap
            }
            return output
        }

        fun correctRomanSuffix(text: String): String? {
            val key = scannedSubjectKey(text)
            val prefix = key.substringBefore(' ')
            val suffix = key.substringAfter(' ')
            val main = glyphBands().singleOrNull() ?: return null
            val runs = bands(width) { x -> main.any { y -> ink[y * width + x] } }
            val trailingStrokes = runs.asReversed().takeWhile { run ->
                if (run.size > main.size * 0.40) false
                else main.count { y -> run.any { x -> ink[y * width + x] } } >= main.size * 0.78
            }.reversed()
            val verifiedMixedSuffix = '1' in suffix && trailingStrokes.size == suffix.length
            if ((trailingStrokes.size <= suffix.length && !verifiedMixedSuffix) || trailingStrokes.size !in 2..3 ||
                trailingStrokes.zipWithNext().any { (a, b) -> b.first - a.last > main.size * 0.46 }
            ) return null
            // Multiple separate full-height strokes provide evidence for a longer printed numeral.
            return "$prefix-${"I".repeat(trailingStrokes.size)}"
        }

        private val IntRange.size get() = last - first + 1
    }

    private fun bands(count: Int, occupied: (Int) -> Boolean): List<IntRange> {
        val bands = mutableListOf<IntRange>()
        var start = -1
        for (i in 0..count) {
            if (i < count && occupied(i)) {
                if (start == -1) start = i
            } else if (start != -1) {
                bands.add(start until i)
                start = -1
            }
        }
        return bands
    }
}
