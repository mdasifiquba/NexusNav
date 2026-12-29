package com.example.mycompose.mouse.accessibility

import android.graphics.Bitmap
import android.graphics.Color
import com.example.mycompose.mouse.live.GeminiLiveProtocol
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin on-device "See & Trace" engine.
 * Extracts clean vector strokes from any visible drawing, photo, or pencil sketch on screen
 * using local adaptive thresholding (shadow/paper-tolerant), solid-region boundary extraction,
 * Zhang-Suen skeletonization, junction-aware polyline tracing, and Douglas-Peucker simplification.
 * Preserves physical aspect ratio so copied drawings never stretch on tall phone screens.
 */
object DrawingPatternVectorizer {

    data class NormRect(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        fun width(): Int = (right - left).coerceAtLeast(1)
        fun height(): Int = (bottom - top).coerceAtLeast(1)
    }

    data class VectorizeResult(
        val strokes: List<ShapeGenerator.StrokeSpec>,
        val sourcePointCount: Int,
        val componentCount: Int,
    )

    fun extractFromBitmap(
        bitmap: Bitmap,
        srcBoundsNorm: NormRect? = null,
        dstBoundsNorm: NormRect = NormRect(140, 220, 860, 820),
        screenWidth: Int,
        screenHeight: Int,
        maxStrokes: Int = DEFAULT_MAX_STROKES,
        maxPointsPerStroke: Int = DEFAULT_MAX_POINTS_PER_STROKE,
    ): VectorizeResult {
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw < 8 || bh < 8) return VectorizeResult(emptyList(), 0, 0)

        val roi = srcBoundsNorm ?: NormRect(30, 80, 970, 920)
        val x0 = ((roi.left.coerceIn(0, 999) / 1000f) * bw).toInt().coerceIn(0, bw - 2)
        val y0 = ((roi.top.coerceIn(0, 999) / 1000f) * bh).toInt().coerceIn(0, bh - 2)
        val x1 = ((roi.right.coerceIn(1, 1000) / 1000f) * bw).toInt().coerceIn(x0 + 2, bw)
        val y1 = ((roi.bottom.coerceIn(1, 1000) / 1000f) * bh).toInt().coerceIn(y0 + 2, bh)

        val cropW = x1 - x0
        val cropH = y1 - y0
        val longEdge = max(cropW, cropH)
        val scale = if (longEdge > WORK_MAX_EDGE) WORK_MAX_EDGE.toFloat() / longEdge else 1f
        val workW = (cropW * scale).roundToInt().coerceIn(24, WORK_MAX_EDGE)
        val workH = (cropH * scale).roundToInt().coerceIn(24, WORK_MAX_EDGE)

        val cropped = Bitmap.createBitmap(bitmap, x0, y0, cropW, cropH)
        val scaled = if (workW != cropW || workH != cropH) {
            Bitmap.createScaledBitmap(cropped, workW, workH, true).also {
                if (it !== cropped) cropped.recycle()
            }
        } else {
            cropped
        }

        val pixels = IntArray(workW * workH)
        scaled.getPixels(pixels, 0, workW, 0, 0, workW, workH)
        scaled.recycle()

        val luma = IntArray(workW * workH) { idx ->
            val px = pixels[idx]
            (Color.red(px) * 3 + Color.green(px) * 6 + Color.blue(px)) / 10
        }

        return extractFromLuma(
            luma = luma,
            width = workW,
            height = workH,
            dstBoundsNorm = dstBoundsNorm,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            maxStrokes = maxStrokes,
            maxPointsPerStroke = maxPointsPerStroke,
        )
    }

    /**
     * Pure JVM-testable extraction pipeline operating on 0..255 luma pixels.
     */
    fun extractFromLuma(
        luma: IntArray,
        width: Int,
        height: Int,
        dstBoundsNorm: NormRect = NormRect(140, 220, 860, 820),
        screenWidth: Int = 1080,
        screenHeight: Int = 2400,
        maxStrokes: Int = DEFAULT_MAX_STROKES,
        maxPointsPerStroke: Int = DEFAULT_MAX_POINTS_PER_STROKE,
    ): VectorizeResult {
        if (width < 12 || height < 12 || luma.size != width * height) {
            return VectorizeResult(emptyList(), 0, 0)
        }

        // 1. Detect whether the image is dark-on-light (paper/whiteboard) or light-on-dark (chalkboard).
        val (darkInk, lightInk) = buildPolarizedMasks(luma, width, height)
        val chosenMask = if (countMask(darkInk) >= countMask(lightInk) / 2 || countMask(lightInk) == 0) {
            darkInk
        } else {
            lightInk
        }

        // 2. Despeckle tiny noise components (paper grain, JPEG artifacts).
        val minComponentSize = max(5, (width * height) / 4200)
        val componentCount = despeckleInPlace(chosenMask, width, height, minComponentSize)
        if (componentCount == 0) {
            return VectorizeResult(emptyList(), 0, 0)
        }

        // 3. Carve solid interiors of thick filled regions (e.g., pupils, silhouettes) into clean outlines
        // while keeping thin strokes intact for thinning.
        hollowDeepInteriors(chosenMask, width, height, radius = 3)

        // 4. Zhang-Suen morphological thinning to 1px 8-connected centerlines.
        zhangSuenThinning(chosenMask, width, height)

        // 5. Trace continuous junction-aware polylines from endpoints, junctions, and loops.
        val rawPolylines = tracePolylines(chosenMask, width, height)
            .filter { pts ->
                pts.size >= 4 && polylineLength(pts) >= 4.5f
            }
        if (rawPolylines.isEmpty()) {
            return VectorizeResult(emptyList(), 0, componentCount)
        }

        // 6. Simplify with Douglas-Peucker and split if needed to fit stroke point caps.
        val simplified = mutableListOf<List<Pair<Float, Float>>>()
        for (poly in rawPolylines) {
            val dp = douglasPeucker(poly, epsilon = 1.45f)
            if (dp.size >= 2) {
                splitAndAppend(dp, maxPointsPerStroke, simplified)
            }
        }
        if (simplified.isEmpty()) {
            return VectorizeResult(emptyList(), 0, componentCount)
        }

        // 7. Keep the most prominent strokes up to maxStrokes and order by nearest-endpoint chaining.
        val selected = simplified
            .sortedByDescending { polylineLength(it) }
            .take(maxStrokes.coerceIn(1, 64))
        val ordered = orderStrokesNearestFirst(selected)

        // 8. Compute tight bounding box and map uniformly (aspect-ratio safe) to destination canvas.
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var rawPointTotal = 0
        for (stroke in ordered) {
            for ((px, py) in stroke) {
                if (px < minX) minX = px
                if (py < minY) minY = py
                if (px > maxX) maxX = px
                if (py > maxY) maxY = py
                rawPointTotal++
            }
        }

        val srcSpanX = (maxX - minX).coerceAtLeast(1f)
        val srcSpanY = (maxY - minY).coerceAtLeast(1f)
        val mapped = mapStrokesAspectSafe(
            strokes = ordered,
            srcMinX = minX,
            srcMinY = minY,
            srcSpanX = srcSpanX,
            srcSpanY = srcSpanY,
            dstBoundsNorm = dstBoundsNorm,
            screenWidth = screenWidth.coerceAtLeast(100),
            screenHeight = screenHeight.coerceAtLeast(100),
        )
        return VectorizeResult(mapped, rawPointTotal, componentCount)
    }

    private fun buildPolarizedMasks(luma: IntArray, w: Int, h: Int): Pair<BooleanArray, BooleanArray> {
        val integral = LongArray((w + 1) * (h + 1))
        val stride = w + 1
        for (y in 0 until h) {
            var rowSum = 0L
            val yOff = y * w
            val prevOff = y * stride
            val curOff = (y + 1) * stride
            for (x in 0 until w) {
                rowSum += luma[yOff + x]
                integral[curOff + x + 1] = integral[prevOff + x + 1] + rowSum
            }
        }

        val radius = (min(w, h) / 14).coerceIn(7, 20)
        val darkMask = BooleanArray(w * h)
        val lightMask = BooleanArray(w * h)

        for (y in 0 until h) {
            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            for (x in 0 until w) {
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                val area = (x1 - x0 + 1) * (y1 - y0 + 1)
                val sum = integral[(y1 + 1) * stride + (x1 + 1)] -
                    integral[y0 * stride + (x1 + 1)] -
                    integral[(y1 + 1) * stride + x0] +
                    integral[y0 * stride + x0]
                val localMean = (sum / area).toInt()
                val v = luma[y * w + x]
                val idx = y * w + x
                if (localMean - v >= ADAPTIVE_DARK_DELTA || (v <= 55 && localMean - v >= 5)) {
                    darkMask[idx] = true
                }
                if (v - localMean >= ADAPTIVE_LIGHT_DELTA) {
                    lightMask[idx] = true
                }
            }
        }
        return darkMask to lightMask
    }

    private fun countMask(mask: BooleanArray): Int {
        var count = 0
        for (b in mask) if (b) count++
        return count
    }

    private fun despeckleInPlace(mask: BooleanArray, w: Int, h: Int, minSize: Int): Int {
        val visited = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        var keptComponents = 0

        for (start in mask.indices) {
            if (!mask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true

            while (head < tail) {
                val cur = queue[head++]
                val cx = cur % w
                val cy = cur / w
                for (dy in -1..1) {
                    val ny = cy + dy
                    if (ny !in 0 until h) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = cx + dx
                        if (nx !in 0 until w) continue
                        val nIdx = ny * w + nx
                        if (mask[nIdx] && !visited[nIdx]) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                }
            }

            if (tail < minSize) {
                for (i in 0 until tail) {
                    mask[queue[i]] = false
                }
            } else {
                keptComponents++
            }
        }
        return keptComponents
    }

    private fun hollowDeepInteriors(mask: BooleanArray, w: Int, h: Int, radius: Int) {
        val deepInterior = BooleanArray(mask.size)
        for (y in radius until h - radius) {
            for (x in radius until w - radius) {
                val idx = y * w + x
                if (!mask[idx]) continue
                var allInk = true
                outer@ for (dy in -radius..radius) {
                    val row = (y + dy) * w
                    for (dx in -radius..radius) {
                        if (!mask[row + x + dx]) {
                            allInk = false
                            break@outer
                        }
                    }
                }
                if (allInk) deepInterior[idx] = true
            }
        }
        for (i in mask.indices) {
            if (deepInterior[i]) mask[i] = false
        }
    }

    private fun zhangSuenThinning(mask: BooleanArray, w: Int, h: Int) {
        val toClear = IntArray(mask.size)
        var pass = 0
        while (pass++ < 28) {
            var changed = false
            for (step in 0..1) {
                var clearCount = 0
                for (y in 1 until h - 1) {
                    val row = y * w
                    for (x in 1 until w - 1) {
                        val idx = row + x
                        if (!mask[idx]) continue
                        val p2 = if (mask[idx - w]) 1 else 0
                        val p3 = if (mask[idx - w + 1]) 1 else 0
                        val p4 = if (mask[idx + 1]) 1 else 0
                        val p5 = if (mask[idx + w + 1]) 1 else 0
                        val p6 = if (mask[idx + w]) 1 else 0
                        val p7 = if (mask[idx + w - 1]) 1 else 0
                        val p8 = if (mask[idx - 1]) 1 else 0
                        val p9 = if (mask[idx - w - 1]) 1 else 0

                        val b = p2 + p3 + p4 + p5 + p6 + p7 + p8 + p9
                        if (b < 2 || b > 6) continue

                        val a = transitions(p2, p3, p4, p5, p6, p7, p8, p9)
                        if (a != 1) continue

                        val c1 = if (step == 0) (p2 * p4 * p6) else (p2 * p4 * p8)
                        val c2 = if (step == 0) (p4 * p6 * p8) else (p2 * p6 * p8)
                        if (c1 == 0 && c2 == 0) {
                            toClear[clearCount++] = idx
                        }
                    }
                }
                if (clearCount > 0) {
                    changed = true
                    for (i in 0 until clearCount) {
                        mask[toClear[i]] = false
                    }
                }
            }
            if (!changed) break
        }
    }

    private fun transitions(
        p2: Int,
        p3: Int,
        p4: Int,
        p5: Int,
        p6: Int,
        p7: Int,
        p8: Int,
        p9: Int,
    ): Int {
        var count = 0
        if (p2 == 0 && p3 == 1) count++
        if (p3 == 0 && p4 == 1) count++
        if (p4 == 0 && p5 == 1) count++
        if (p5 == 0 && p6 == 1) count++
        if (p6 == 0 && p7 == 1) count++
        if (p7 == 0 && p8 == 1) count++
        if (p8 == 0 && p9 == 1) count++
        if (p9 == 0 && p2 == 1) count++
        return count
    }

    private fun tracePolylines(mask: BooleanArray, w: Int, h: Int): List<List<Pair<Float, Float>>> {
        val deg = IntArray(mask.size)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                if (!mask[idx]) continue
                var c = 0
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if ((dx != 0 || dy != 0) && mask[(y + dy) * w + (x + dx)]) c++
                    }
                }
                deg[idx] = c
            }
        }

        val visitedPixel = BooleanArray(mask.size)
        val strokes = mutableListOf<List<Pair<Float, Float>>>()

        fun walkFrom(startIdx: Int, firstNeighbor: Int? = null): List<Pair<Float, Float>> {
            val pts = mutableListOf<Pair<Float, Float>>()
            var cur = startIdx
            var prev = -1
            var forcedNext = firstNeighbor
            visitedPixel[cur] = true
            pts.add((cur % w).toFloat() to (cur / w).toFloat())

            var guard = 0
            while (guard++ < mask.size) {
                val cx = cur % w
                val cy = cur / w

                val next = if (forcedNext != null) {
                    forcedNext.also { forcedNext = null }
                } else {
                    pickNextSkeletonNeighbor(mask, visitedPixel, deg, w, h, cur, prev)
                } ?: break

                visitedPixel[next] = true
                pts.add((next % w).toFloat() to (next / w).toFloat())
                prev = cur
                cur = next

                // Stop cleanly at endpoints or junctions (unless it just started at a junction)
                if (deg[cur] != 2 && pts.size > 2) {
                    break
                }
                if (cur == startIdx) break
            }

            // Close loop visually if it stopped adjacent to startIdx
            if (pts.size >= 6) {
                val sx = startIdx % w
                val sy = startIdx / w
                val ex = cur % w
                val ey = cur / w
                if (abs(sx - ex) <= 1 && abs(sy - ey) <= 1 && cur != startIdx) {
                    pts.add(sx.toFloat() to sy.toFloat())
                }
            }
            return pts
        }

        // Phase 1: trace from endpoints (degree == 1)
        for (idx in mask.indices) {
            if (mask[idx] && !visitedPixel[idx] && deg[idx] == 1) {
                strokes.add(walkFrom(idx))
            }
        }

        // Phase 2: trace from junctions (degree >= 3) along unvisited branches
        for (idx in mask.indices) {
            if (!mask[idx] || deg[idx] < 3) continue
            val cx = idx % w
            val cy = idx / w
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = cx + dx
                    val ny = cy + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val nIdx = ny * w + nx
                    if (mask[nIdx] && !visitedPixel[nIdx]) {
                        strokes.add(walkFrom(idx, firstNeighbor = nIdx))
                    }
                }
            }
        }

        // Phase 3: trace remaining closed loops (degree == 2 everywhere)
        for (idx in mask.indices) {
            if (mask[idx] && !visitedPixel[idx]) {
                strokes.add(walkFrom(idx))
            }
        }

        return strokes
    }

    private fun pickNextSkeletonNeighbor(
        mask: BooleanArray,
        visited: BooleanArray,
        deg: IntArray,
        w: Int,
        h: Int,
        cur: Int,
        prev: Int,
    ): Int? {
        val cx = cur % w
        val cy = cur / w
        val dirX = if (prev >= 0) cx - (prev % w) else 0
        val dirY = if (prev >= 0) cy - (prev / w) else 0

        var bestIdx = -1
        var bestScore = -1000
        for (dy in -1..1) {
            val ny = cy + dy
            if (ny !in 0 until h) continue
            for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val nx = cx + dx
                if (nx !in 0 until w) continue
                val nIdx = ny * w + nx
                if (!mask[nIdx] || nIdx == prev) continue
                if (visited[nIdx]) continue

                var score = 0
                if (prev >= 0) {
                    // Prefer continuing smoothly in the current tangent direction
                    score += (dx * dirX + dy * dirY) * 10
                }
                // Prefer 4-connected steps slightly over diagonals when tied
                if (dx == 0 || dy == 0) score += 2
                // Slightly prefer continuing along degree-2 chains before jumping into another junction
                if (deg[nIdx] == 2) score += 3

                if (score > bestScore) {
                    bestScore = score
                    bestIdx = nIdx
                }
            }
        }
        return bestIdx.takeIf { it >= 0 }
    }

    private fun douglasPeucker(pts: List<Pair<Float, Float>>, epsilon: Float): List<Pair<Float, Float>> {
        if (pts.size <= 2) return pts
        var maxDist = 0f
        var index = 0
        val start = pts.first()
        val end = pts.last()
        for (i in 1 until pts.size - 1) {
            val d = pointToSegmentDist(pts[i], start, end)
            if (d > maxDist) {
                maxDist = d
                index = i
            }
        }
        return if (maxDist > epsilon) {
            val left = douglasPeucker(pts.subList(0, index + 1), epsilon)
            val right = douglasPeucker(pts.subList(index, pts.size), epsilon)
            left.dropLast(1) + right
        } else {
            listOf(start, end)
        }
    }

    private fun pointToSegmentDist(
        p: Pair<Float, Float>,
        a: Pair<Float, Float>,
        b: Pair<Float, Float>,
    ): Float {
        val dx = b.first - a.first
        val dy = b.second - a.second
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-6f) return hypot(p.first - a.first, p.second - a.second)
        val t = (((p.first - a.first) * dx + (p.second - a.second) * dy) / lenSq).coerceIn(0f, 1f)
        val projX = a.first + t * dx
        val projY = a.second + t * dy
        return hypot(p.first - projX, p.second - projY)
    }

    private fun splitAndAppend(
        pts: List<Pair<Float, Float>>,
        maxPts: Int,
        out: MutableList<List<Pair<Float, Float>>>,
    ) {
        if (pts.size <= maxPts) {
            out.add(pts)
            return
        }
        var i = 0
        val step = (maxPts - 1).coerceAtLeast(2)
        while (i < pts.size - 1) {
            val end = min(pts.size, i + maxPts)
            out.add(pts.subList(i, end))
            if (end == pts.size) break
            i += step
        }
    }

    private fun polylineLength(pts: List<Pair<Float, Float>>): Float {
        var total = 0f
        for (i in 1 until pts.size) {
            total += hypot(pts[i].first - pts[i - 1].first, pts[i].second - pts[i - 1].second)
        }
        return total
    }

    private fun orderStrokesNearestFirst(strokes: List<List<Pair<Float, Float>>>): List<List<Pair<Float, Float>>> {
        if (strokes.size <= 2) return strokes
        val remaining = strokes.toMutableList()
        val result = ArrayList<List<Pair<Float, Float>>>(strokes.size)
        // Start from the top-most / largest anchor stroke
        var current = remaining.removeAt(0)
        result.add(current)
        while (remaining.isNotEmpty()) {
            val curEnd = current.last()
            var bestIdx = 0
            var bestReverse = false
            var bestDist = Float.MAX_VALUE
            for (i in remaining.indices) {
                val cand = remaining[i]
                val dStart = hypot(cand.first().first - curEnd.first, cand.first().second - curEnd.second)
                val dEnd = hypot(cand.last().first - curEnd.first, cand.last().second - curEnd.second)
                if (dStart < bestDist) {
                    bestDist = dStart
                    bestIdx = i
                    bestReverse = false
                }
                if (dEnd < bestDist) {
                    bestDist = dEnd
                    bestIdx = i
                    bestReverse = true
                }
            }
            val picked = remaining.removeAt(bestIdx)
            current = if (bestReverse) picked.reversed() else picked
            result.add(current)
        }
        return result
    }

    private fun mapStrokesAspectSafe(
        strokes: List<List<Pair<Float, Float>>>,
        srcMinX: Float,
        srcMinY: Float,
        srcSpanX: Float,
        srcSpanY: Float,
        dstBoundsNorm: NormRect,
        screenWidth: Int,
        screenHeight: Int,
    ): List<ShapeGenerator.StrokeSpec> {
        val dstPxLeft = (dstBoundsNorm.left.coerceIn(0, 1000) / 1000f) * (screenWidth - 1)
        val dstPxTop = (dstBoundsNorm.top.coerceIn(0, 1000) / 1000f) * (screenHeight - 1)
        val dstPxRight = (dstBoundsNorm.right.coerceIn(1, 1000) / 1000f) * (screenWidth - 1)
        val dstPxBottom = (dstBoundsNorm.bottom.coerceIn(1, 1000) / 1000f) * (screenHeight - 1)

        val dstPxW = (dstPxRight - dstPxLeft).coerceAtLeast(20f)
        val dstPxH = (dstPxBottom - dstPxTop).coerceAtLeast(20f)
        val uniformScale = min(dstPxW / srcSpanX, dstPxH / srcSpanY)
        val drawnPxW = srcSpanX * uniformScale
        val drawnPxH = srcSpanY * uniformScale
        val offsetPxX = dstPxLeft + (dstPxW - drawnPxW) / 2f
        val offsetPxY = dstPxTop + (dstPxH - drawnPxH) / 2f

        val maxN = GeminiLiveProtocol.NORMALIZED_MAX
        return strokes.map { stroke ->
            val normPts = stroke.map { (sx, sy) ->
                val px = offsetPxX + (sx - srcMinX) * uniformScale
                val py = offsetPxY + (sy - srcMinY) * uniformScale
                val nx = ((px / (screenWidth - 1).coerceAtLeast(1)) * maxN).roundToInt().coerceIn(0, maxN)
                val ny = ((py / (screenHeight - 1).coerceAtLeast(1)) * maxN).roundToInt().coerceIn(0, maxN)
                nx to ny
            }.distinctConsecutive()

            // Classify sharp polygon-like strokes vs curved organic strokes
            val smooth = normPts.size >= 4
            ShapeGenerator.StrokeSpec(points = normPts, smooth = smooth)
        }.filter { it.points.size >= 2 }
    }

    private fun List<Pair<Int, Int>>.distinctConsecutive(): List<Pair<Int, Int>> {
        if (size <= 1) return this
        val out = ArrayList<Pair<Int, Int>>(size)
        for (p in this) {
            if (out.isEmpty() || out.last() != p) out.add(p)
        }
        return out
    }

    private const val WORK_MAX_EDGE = 260
    private const val ADAPTIVE_DARK_DELTA = 14
    private const val ADAPTIVE_LIGHT_DELTA = 18
    const val DEFAULT_MAX_STROKES = 52
    const val DEFAULT_MAX_POINTS_PER_STROKE = 80
}
