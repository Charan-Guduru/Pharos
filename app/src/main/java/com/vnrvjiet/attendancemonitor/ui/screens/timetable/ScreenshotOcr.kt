package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal object ScreenshotOcr {
    // Bound decoding and pixel buffers before OCR. Geometry stays normalized after scaling.
    private const val MAX_EDGE = 2400

    suspend fun extract(context: Context, uri: Uri, progress: (String) -> Unit): ScanTable {
        progress("Preparing image")
        val bitmap = withContext(Dispatchers.IO) { decode(context, uri) }
        return extract(bitmap, progress)
    }

    suspend fun extract(bitmap: Bitmap, progress: (String) -> Unit = {}): ScanTable =
        withContext(Dispatchers.Default) {
            val bounded = if (maxOf(bitmap.width, bitmap.height) > MAX_EDGE) {
                val (width, height) = bounds(bitmap.width, bitmap.height)
                Bitmap.createScaledBitmap(bitmap, width, height, true)
            } else bitmap
            val source = normalizeDarkBackground(bounded)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            try {
                var best: OrientedScan? = null
                for (angle in listOf(0f, 90f, 270f, 180f)) {
                    ensureActive()
                    val oriented = if (angle == 0f) source else transform(source, Matrix().apply { postRotate(angle) })
                    progress(if (angle == 0f) "Reading timetable text" else "Checking image orientation")
                    val prepared = prepareTextImage(oriented)
                    val recognized = recognizer.process(InputImage.fromBitmap(prepared.bitmap, 0)).await()
                    val words = recognized.textBlocks.flatMap { it.lines }.flatMapIndexed { index, line ->
                        line.elements.mapNotNull { element ->
                            val box = element.boundingBox ?: return@mapNotNull null
                            ScanWord(element.text, ScanBox(
                                (box.left - prepared.margin).toDouble() / prepared.width,
                                (box.top - prepared.margin).toDouble() / prepared.height,
                                (box.right - prepared.margin).toDouble() / prepared.width,
                                (box.bottom - prepared.margin).toDouble() / prepared.height
                            ), index)
                        }
                    }
                    progress("Reconstructing timetable grid")
                    val grid = if (words.isNotEmpty()) ScreenshotGridDetector.detect(oriented)
                        else ScanGrid(emptyList(), emptyList())
                    val table = ScreenshotTableParser.reconstruct(words, grid)
                    val candidate = OrientedScan(oriented, words, grid, table)
                    if (best == null || score(table) > score(best.table)) best = candidate
                    // Vertical text can look like a single day label in a sideways image. Require clock evidence.
                    if (table.entries.isNotEmpty() && table.columns.any { it.valid }) break
                }
                val selected = checkNotNull(best)
                val recovered = if (selected.table.repairZones.isEmpty()) emptyMap() else {
                    progress("Checking ambiguous cell text")
                    ScreenshotCellRecovery.read(selected.image, selected.table.repairZones, recognizer)
                }
                (if (recovered.isEmpty()) selected.table
                    else ScreenshotTableParser.reconstruct(selected.words, selected.grid, recovered))
                    .copy(repairZones = emptyList())
            } finally {
                recognizer.close()
            }
        }

    private data class TextImage(val bitmap: Bitmap, val margin: Int, val width: Int, val height: Int)

    private fun prepareTextImage(bitmap: Bitmap): TextImage {
        val longEdge = maxOf(bitmap.width, bitmap.height)
        if (longEdge >= 1200) return TextImage(bitmap, 0, bitmap.width, bitmap.height)
        // Small cropped tables benefit from larger text and a quiet margin around the outer rows.
        val scale = (2000.0 / longEdge).coerceAtMost(2.5)
        val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val margin = (minOf(width, height) * 0.05).roundToInt()
        val output = Bitmap.createBitmap(width + margin * 2, height + margin * 2, Bitmap.Config.ARGB_8888)
        Canvas(output).apply {
            drawColor(android.graphics.Color.WHITE)
            drawBitmap(bitmap, null, android.graphics.Rect(margin, margin, margin + width, margin + height),
                Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return TextImage(output, margin, width, height)
    }

    private fun normalizeDarkBackground(bitmap: Bitmap): Bitmap {
        val columns = 17
        var dark = 0
        for (y in 0 until columns) for (x in 0 until columns) {
            val color = bitmap.getPixel(x * (bitmap.width - 1) / (columns - 1), y * (bitmap.height - 1) / (columns - 1))
            if (color ushr 24 >= 128 && (color ushr 16 and 255) + (color ushr 8 and 255) + (color and 255) < 300) dark++
        }
        if (dark * 4 < columns * columns * 3) return bitmap
        val output = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(output).drawBitmap(bitmap, 0f, 0f, Paint().apply {
            colorFilter = ColorMatrixColorFilter(floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            ))
        })
        return output
    }

    private data class OrientedScan(val image: Bitmap, val words: List<ScanWord>, val grid: ScanGrid, val table: ScanTable)

    private fun score(table: ScanTable) =
        table.days.size * 12 + table.columns.count { it.valid } * 16 + table.entries.size.coerceAtMost(50)

    private fun decode(context: Context, uri: Uri): Bitmap {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val (width, height) = bounds(info.size.width, info.size.height)
                decoder.setTargetSize(width, height)
            }
        }

        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        require(options.outWidth > 0 && options.outHeight > 0)
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / sample > MAX_EDGE) sample *= 2
        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("Could not decode the selected image")
        val orientation = resolver.openInputStream(uri)?.use {
            try {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } catch (_: java.io.IOException) {
                ExifInterface.ORIENTATION_NORMAL
            }
        }
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
            }
        }
        return if (matrix.isIdentity) bitmap else transform(bitmap, matrix)
    }

    private fun bounds(width: Int, height: Int): Pair<Int, Int> {
        val scale = (MAX_EDGE.toDouble() / maxOf(width, height)).coerceAtMost(1.0)
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    private fun transform(bitmap: Bitmap, matrix: Matrix): Bitmap =
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

internal object ScreenshotGridDetector {
    suspend fun detect(bitmap: Bitmap): ScanGrid {
        val width = bitmap.width
        val height = bitmap.height
        val count = width * height
        val ink = ByteArray(count)
        val row = IntArray(width)
        val histogram = IntArray(256)
        for (y in 0 until height) {
            currentCoroutineContext().ensureActive()
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            for (x in row.indices) {
                val color = row[x]
                val alpha = color ushr 24
                val gray = (54 * (color ushr 16 and 255) + 183 * (color ushr 8 and 255) + 19 * (color and 255)) ushr 8
                val value = (gray * alpha + 255 * (255 - alpha)) / 255
                ink[y * width + x] = value.toByte()
                histogram[value]++
            }
        }
        val context = currentCoroutineContext()
        val median = quantile(histogram, count / 2)
        val dark = median >= 128
        val extreme = if (dark) quantile(histogram, count / 400) else quantile(histogram, count - count / 400)
        val threshold = (median * 0.70 + extreme * 0.30).roundToInt()
        val mask = ByteArray(count) { i ->
            if (i % width == 0) context.ensureActive()
            val value = ink[i].toInt() and 255
            if ((dark && value < threshold) || (!dark && value > threshold)) 1 else 0
        }
        return ScanGrid(
            scanRules(height, width) { along, across -> mask[along * width + across] != 0.toByte() },
            scanRules(width, height) { along, across -> mask[across * width + along] != 0.toByte() }
        )
    }

    private fun quantile(histogram: IntArray, count: Int): Int {
        var cumulative = 0
        for (i in histogram.indices) {
            cumulative += histogram[i]
            if (cumulative > count) return i
        }
        return 255
    }

    private suspend fun scanRules(positions: Int, length: Int, isInk: (Int, Int) -> Boolean): List<ScanRule> {
        val tracks = mutableListOf<MutableList<ScanRule>>()
        val minRun = length * 0.055
        val maxGap = length * 0.003
        for (i in 0 until positions) {
            currentCoroutineContext().ensureActive()
            var first = -1
            var last = -1
            var filled = 0
            for (j in 0..length) {
                if (j < length && isInk(i, j)) {
                    if (first == -1) first = j
                    last = j
                    filled++
                } else if (first != -1 && (j == length || j - last > maxGap)) {
                    if (last - first >= minRun && filled >= (last - first + 1) * 0.78) {
                        val rule = ScanRule((i + 0.5) / positions, first.toDouble() / length, (last + 1.0) / length)
                        val track = tracks.asReversed().firstOrNull { group ->
                            val prev = group.last()
                            rule.at - prev.at <= 0.004 &&
                                minOf(rule.to, prev.to) - maxOf(rule.from, prev.from) >=
                                minOf(rule.to - rule.from, prev.to - prev.from) * 0.75
                        }
                        if (track != null) track.add(rule) else tracks.add(mutableListOf(rule))
                    }
                    first = -1
                    filled = 0
                }
            }
        }
        return tracks.map { track ->
            ScanRule(track.map { it.at }.average(), track.minOf { it.from }, track.maxOf { it.to })
        }
    }
}
