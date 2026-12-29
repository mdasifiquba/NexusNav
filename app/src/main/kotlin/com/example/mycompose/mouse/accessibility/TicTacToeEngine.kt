package com.example.mycompose.mouse.accessibility

import android.graphics.Bitmap
import android.graphics.Color
import com.example.mycompose.mouse.live.GeminiLiveProtocol
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Zero-thinking-latency Tic-Tac-Toe board detector and unbeatable Minimax solver.
 * Reads a 3x3 hand-drawn or on-screen board from a captured Bitmap/luma buffer,
 * computes the optimal winning or blocking move in <1ms, and emits exact cell tap
 * or aspect-corrected 'X'/'O' draw strokes.
 */
object TicTacToeEngine {

    enum class MoveReason {
        WINNING_MOVE,
        BLOCKING_MOVE,
        STRATEGIC_MOVE,
        ALREADY_OVER,
    }

    data class CellRectNorm(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
    }

    data class BoardDetection(
        val board: CharArray,
        val gridBoundsNorm: DrawingPatternVectorizer.NormRect,
        val cellRectsNorm: List<CellRectNorm>,
        val detectedFromScreen: Boolean,
    ) {
        fun formatBoard(): String = buildString {
            for (r in 0..2) {
                if (r > 0) append(" | ")
                for (c in 0..2) {
                    val ch = board[r * 3 + c]
                    append(if (ch == ' ') '.' else ch)
                }
            }
        }
    }

    data class MoveResult(
        val cellIndex: Int, // 0..8, or -1 if game over
        val reason: MoveReason,
        val winner: Char?, // 'X', 'O', 'D' (draw), or null
        val boardAfterMove: CharArray,
    )

    fun parseBoardString(raw: String): CharArray? {
        val cleaned = raw.uppercase().filter { it in charArrayOf('X', 'O', '_', '.', '-', ' ') }
        if (cleaned.length != 9) return null
        return CharArray(9) { i ->
            when (cleaned[i]) {
                'X' -> 'X'
                'O' -> 'O'
                else -> ' '
            }
        }
    }

    fun checkWinner(board: CharArray): Char? {
        for (line in WIN_LINES) {
            val a = board[line[0]]
            if (a != ' ' && a == board[line[1]] && a == board[line[2]]) {
                return a
            }
        }
        return if (board.none { it == ' ' }) 'D' else null
    }

    fun chooseBestMove(board: CharArray, aiMark: Char = 'X'): MoveResult {
        require(board.size == 9) { "Board must have 9 cells" }
        val ai = if (aiMark.uppercaseChar() == 'O') 'O' else 'X'
        val opp = if (ai == 'X') 'O' else 'X'

        val existingWinner = checkWinner(board)
        if (existingWinner != null) {
            return MoveResult(
                cellIndex = -1,
                reason = MoveReason.ALREADY_OVER,
                winner = existingWinner,
                boardAfterMove = board.copyOf(),
            )
        }

        // 1. Immediate win check
        findImmediateWinningCell(board, ai)?.let { winIdx ->
            val next = board.copyOf().apply { this[winIdx] = ai }
            return MoveResult(winIdx, MoveReason.WINNING_MOVE, checkWinner(next), next)
        }

        // 2. Immediate threat block check ("कहाँ बनाने से मैं हार जाऊंगा")
        findImmediateWinningCell(board, opp)?.let { blockIdx ->
            val next = board.copyOf().apply { this[blockIdx] = ai }
            return MoveResult(blockIdx, MoveReason.BLOCKING_MOVE, checkWinner(next), next)
        }

        // 3. Full Minimax with strategic priority order (center -> corners -> edges)
        var bestScore = Int.MIN_VALUE
        var bestIdx = -1
        for (idx in STRATEGIC_ORDER) {
            if (board[idx] != ' ') continue
            board[idx] = ai
            val score = minimax(board, depth = 0, isMaximizing = false, ai = ai, opp = opp)
            board[idx] = ' '
            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }

        val next = board.copyOf()
        if (bestIdx >= 0) next[bestIdx] = ai
        return MoveResult(bestIdx, MoveReason.STRATEGIC_MOVE, checkWinner(next), next)
    }

    private fun findImmediateWinningCell(board: CharArray, mark: Char): Int? {
        for (idx in 0 until 9) {
            if (board[idx] != ' ') continue
            board[idx] = mark
            val won = checkWinner(board) == mark
            board[idx] = ' '
            if (won) return idx
        }
        return null
    }

    private fun minimax(
        board: CharArray,
        depth: Int,
        isMaximizing: Boolean,
        ai: Char,
        opp: Char,
    ): Int {
        when (checkWinner(board)) {
            ai -> return 10 - depth
            opp -> return depth - 10
            'D' -> return 0
        }
        if (isMaximizing) {
            var best = Int.MIN_VALUE
            for (i in 0 until 9) {
                if (board[i] != ' ') continue
                board[i] = ai
                best = max(best, minimax(board, depth + 1, false, ai, opp))
                board[i] = ' '
            }
            return best
        } else {
            var best = Int.MAX_VALUE
            for (i in 0 until 9) {
                if (board[i] != ' ') continue
                board[i] = opp
                best = min(best, minimax(board, depth + 1, true, ai, opp))
                board[i] = ' '
            }
            return best
        }
    }

    fun detectBoardFromBitmap(
        bitmap: Bitmap,
        roiNorm: DrawingPatternVectorizer.NormRect = DEFAULT_BOARD_ROI,
    ): BoardDetection? {
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw < 32 || bh < 32) return null

        val x0 = ((roiNorm.left.coerceIn(0, 999) / 1000f) * bw).toInt().coerceIn(0, bw - 2)
        val y0 = ((roiNorm.top.coerceIn(0, 999) / 1000f) * bh).toInt().coerceIn(0, bh - 2)
        val x1 = ((roiNorm.right.coerceIn(1, 1000) / 1000f) * bw).toInt().coerceIn(x0 + 2, bw)
        val y1 = ((roiNorm.bottom.coerceIn(1, 1000) / 1000f) * bh).toInt().coerceIn(y0 + 2, bh)

        val cropW = x1 - x0
        val cropH = y1 - y0
        val scale = if (max(cropW, cropH) > WORK_MAX_EDGE) WORK_MAX_EDGE.toFloat() / max(cropW, cropH) else 1f
        val workW = (cropW * scale).roundToInt().coerceIn(48, WORK_MAX_EDGE)
        val workH = (cropH * scale).roundToInt().coerceIn(48, WORK_MAX_EDGE)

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

        val luma = IntArray(workW * workH) { i ->
            val px = pixels[i]
            (Color.red(px) * 3 + Color.green(px) * 6 + Color.blue(px)) / 10
        }
        return detectBoardFromLuma(luma, workW, workH, roiNorm)
    }

    /**
     * Pure JVM-testable 3x3 board & X/O detector from grayscale luma pixels.
     */
    fun detectBoardFromLuma(
        luma: IntArray,
        width: Int,
        height: Int,
        roiNorm: DrawingPatternVectorizer.NormRect = DrawingPatternVectorizer.NormRect(0, 0, 1000, 1000),
    ): BoardDetection? {
        if (width < 36 || height < 36 || luma.size != width * height) return null

        val ink = buildAdaptiveInkMask(luma, width, height)
        val rawBbox = findInkBoundingBox(ink, width, height) ?: return null
        val gLeft = rawBbox[0]
        val gTop = rawBbox[1]
        val gRight = rawBbox[2]
        val gBottom = rawBbox[3]
        val gw = gRight - gLeft + 1
        val gh = gBottom - gTop + 1
        if (gw < 24 || gh < 24) return null

        val colDensity = FloatArray(gw)
        for (x in 0 until gw) {
            var cnt = 0
            for (y in gTop..gBottom) {
                if (ink[y * width + (gLeft + x)]) cnt++
            }
            colDensity[x] = cnt.toFloat() / gh
        }
        val rowDensity = FloatArray(gh)
        for (y in 0 until gh) {
            var cnt = 0
            val rowOff = (gTop + y) * width
            for (x in gLeft..gRight) {
                if (ink[rowOff + x]) cnt++
            }
            rowDensity[y] = cnt.toFloat() / gw
        }

        // Trim outer drawn box borders if user drew an enclosing box around the 3x3 grid.
        val innerLeft = if (colDensity.take(max(2, gw / 14)).maxOrNull() ?: 0f > 0.40f) gLeft + gw / 24 else gLeft
        val innerRight = if (colDensity.takeLast(max(2, gw / 14)).maxOrNull() ?: 0f > 0.40f) gRight - gw / 24 else gRight
        val innerTop = if (rowDensity.take(max(2, gh / 14)).maxOrNull() ?: 0f > 0.40f) gTop + gh / 24 else gTop
        val innerBottom = if (rowDensity.takeLast(max(2, gh / 14)).maxOrNull() ?: 0f > 0.40f) gBottom - gh / 24 else gBottom

        val xCuts = findTwoGridDividers(colDensity, gLeft, innerLeft, innerRight)
        val yCuts = findTwoGridDividers(rowDensity, gTop, innerTop, innerBottom)

        val xBounds = intArrayOf(innerLeft, xCuts.first, xCuts.second, innerRight)
        val yBounds = intArrayOf(innerTop, yCuts.first, yCuts.second, innerBottom)

        val board = CharArray(9) { ' ' }
        val cellRects = ArrayList<CellRectNorm>(9)

        for (r in 0..2) {
            for (c in 0..2) {
                val cl = xBounds[c]
                val cr = xBounds[c + 1]
                val ct = yBounds[r]
                val cb = yBounds[r + 1]
                board[r * 3 + c] = classifyCell(ink, width, cl, ct, cr, cb)
                cellRects.add(
                    CellRectNorm(
                        left = mapWorkXToNorm(cl, width, roiNorm),
                        top = mapWorkYToNorm(ct, height, roiNorm),
                        right = mapWorkXToNorm(cr, width, roiNorm),
                        bottom = mapWorkYToNorm(cb, height, roiNorm),
                    ),
                )
            }
        }

        val gridNorm = DrawingPatternVectorizer.NormRect(
            left = mapWorkXToNorm(innerLeft, width, roiNorm),
            top = mapWorkYToNorm(innerTop, height, roiNorm),
            right = mapWorkXToNorm(innerRight, width, roiNorm),
            bottom = mapWorkYToNorm(innerBottom, height, roiNorm),
        )
        return BoardDetection(board, gridNorm, cellRects, detectedFromScreen = true)
    }

    fun buildMarkStrokes(
        mark: Char,
        cell: CellRectNorm,
        screenWidth: Int,
        screenHeight: Int,
    ): List<ShapeGenerator.StrokeSpec> {
        val wPx = screenWidth.coerceAtLeast(100)
        val hPx = screenHeight.coerceAtLeast(100)
        val leftPx = (cell.left / 1000f) * (wPx - 1)
        val rightPx = (cell.right / 1000f) * (wPx - 1)
        val topPx = (cell.top / 1000f) * (hPx - 1)
        val bottomPx = (cell.bottom / 1000f) * (hPx - 1)

        val cellW = (rightPx - leftPx).coerceAtLeast(16f)
        val cellH = (bottomPx - topPx).coerceAtLeast(16f)
        val cx = (leftPx + rightPx) / 2f
        val cy = (topPx + bottomPx) / 2f
        val half = min(cellW, cellH) * 0.27f

        fun toNorm(px: Float, py: Float): Pair<Int, Int> {
            val nx = ((px / (wPx - 1)) * GeminiLiveProtocol.NORMALIZED_MAX).roundToInt()
                .coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX)
            val ny = ((py / (hPx - 1)) * GeminiLiveProtocol.NORMALIZED_MAX).roundToInt()
                .coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX)
            return nx to ny
        }

        return if (mark.uppercaseChar() == 'O') {
            val pts = ArrayList<Pair<Int, Int>>(21)
            for (i in 0..20) {
                val rad = (-90f + (i / 20f) * 372f) * (PI.toFloat() / 180f)
                pts.add(toNorm(cx + cos(rad) * half, cy + sin(rad) * half))
            }
            listOf(ShapeGenerator.StrokeSpec(pts, smooth = true))
        } else {
            listOf(
                ShapeGenerator.StrokeSpec(
                    listOf(toNorm(cx - half, cy - half), toNorm(cx + half, cy + half)),
                    smooth = false,
                ),
                ShapeGenerator.StrokeSpec(
                    listOf(toNorm(cx + half, cy - half), toNorm(cx - half, cy + half)),
                    smooth = false,
                ),
            )
        }
    }

    fun defaultCellsForRect(grid: DrawingPatternVectorizer.NormRect): List<CellRectNorm> {
        val out = ArrayList<CellRectNorm>(9)
        for (r in 0..2) {
            val t = grid.top + (grid.height() * r) / 3
            val b = grid.top + (grid.height() * (r + 1)) / 3
            for (c in 0..2) {
                val l = grid.left + (grid.width() * c) / 3
                val rEdge = grid.left + (grid.width() * (c + 1)) / 3
                out.add(CellRectNorm(l, t, rEdge, b))
            }
        }
        return out
    }

    private fun buildAdaptiveInkMask(luma: IntArray, w: Int, h: Int): BooleanArray {
        val integral = LongArray((w + 1) * (h + 1))
        val stride = w + 1
        for (y in 0 until h) {
            var rowSum = 0L
            for (x in 0 until w) {
                rowSum += luma[y * w + x]
                integral[(y + 1) * stride + x + 1] = integral[y * stride + x + 1] + rowSum
            }
        }
        val radius = (min(w, h) / 14).coerceIn(7, 18)
        val dark = BooleanArray(w * h)
        val light = BooleanArray(w * h)
        var darkCount = 0
        var lightCount = 0

        for (y in 0 until h) {
            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            for (x in 0 until w) {
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                val area = (x1 - x0 + 1) * (y1 - y0 + 1)
                val sum = integral[(y1 + 1) * stride + x1 + 1] -
                    integral[y0 * stride + x1 + 1] -
                    integral[(y1 + 1) * stride + x0] +
                    integral[y0 * stride + x0]
                val mean = (sum / area).toInt()
                val v = luma[y * w + x]
                val idx = y * w + x
                if (mean - v >= 15) {
                    dark[idx] = true
                    darkCount++
                } else if (v - mean >= 18) {
                    light[idx] = true
                    lightCount++
                }
            }
        }
        return if (darkCount >= lightCount / 2 || lightCount == 0) dark else light
    }

    private fun findInkBoundingBox(ink: BooleanArray, w: Int, h: Int): IntArray? {
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 2 until h - 2) {
            val row = y * w
            for (x in 2 until w - 2) {
                if (ink[row + x]) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (maxX > minX && maxY > minY) intArrayOf(minX, minY, maxX, maxY) else null
    }

    private fun findTwoGridDividers(
        density: FloatArray,
        origin: Int,
        innerStart: Int,
        innerEnd: Int,
    ): Pair<Int, Int> {
        val span = (innerEnd - innerStart).coerceAtLeast(9)
        val firstStart = (innerStart + (span * 0.22f).toInt()) - origin
        val firstEnd = (innerStart + (span * 0.44f).toInt()) - origin
        val secondStart = (innerStart + (span * 0.56f).toInt()) - origin
        val secondEnd = (innerStart + (span * 0.78f).toInt()) - origin

        fun bestPeak(from: Int, to: Int, fallback: Int): Int {
            var bestIdx = -1
            var bestVal = 0.26f
            for (i in from.coerceIn(0, density.lastIndex)..to.coerceIn(0, density.lastIndex)) {
                if (density[i] > bestVal) {
                    bestVal = density[i]
                    bestIdx = i
                }
            }
            return if (bestIdx >= 0) origin + bestIdx else fallback
        }

        val cut1 = bestPeak(firstStart, firstEnd, innerStart + span / 3)
        val cut2 = bestPeak(secondStart, secondEnd, innerStart + (span * 2) / 3)
        return min(cut1, cut2 - 4) to max(cut2, cut1 + 4)
    }

    private fun classifyCell(
        ink: BooleanArray,
        stride: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): Char {
        val cw = (right - left).coerceAtLeast(1)
        val ch = (bottom - top).coerceAtLeast(1)
        val padX = (cw * 0.17f).roundToInt().coerceAtLeast(1)
        val padY = (ch * 0.17f).roundToInt().coerceAtLeast(1)
        val x0 = left + padX
        val x1 = right - padX
        val y0 = top + padY
        val y1 = bottom - padY
        if (x1 <= x0 + 3 || y1 <= y0 + 3) return ' '

        val iw = x1 - x0 + 1
        val ih = y1 - y0 + 1
        val totalArea = iw * ih
        val cx = (x0 + x1) / 2f
        val cy = (y0 + y1) / 2f
        val maxR = min(iw, ih) * 0.5f

        var inkCount = 0
        var centerInk = 0
        var centerArea = 0
        var ringInk = 0
        var ringArea = 0
        var diagInk = 0
        var axialInk = 0
        val sectorHits = BooleanArray(8)

        for (y in y0..y1) {
            val ny = (y - y0).toFloat() / (ih - 1).coerceAtLeast(1)
            val rowOff = y * stride
            for (x in x0..x1) {
                val nx = (x - x0).toFloat() / (iw - 1).coerceAtLeast(1)
                val inCenter = nx in 0.36f..0.64f && ny in 0.36f..0.64f
                val inRing = !inCenter && nx in 0.08f..0.92f && ny in 0.08f..0.92f
                if (inCenter) centerArea++
                if (inRing) ringArea++

                if (!ink[rowOff + x]) continue
                inkCount++
                if (inCenter) centerInk++
                if (inRing) ringInk++

                val dx = x - cx
                val dy = y - cy
                val r = kotlin.math.hypot(dx, dy)
                if (r > maxR * 0.25f) {
                    val angle = atan2(dy, dx) + PI.toFloat()
                    val sector = ((angle / (2f * PI.toFloat())) * 8f).toInt().coerceIn(0, 7)
                    sectorHits[sector] = true
                }

                // Distance to main diagonals (x == y or x == 1-y) vs horizontal/vertical midlines
                val dDiag = min(kotlin.math.abs(nx - ny), kotlin.math.abs(nx - (1f - ny)))
                val dAxial = min(kotlin.math.abs(nx - 0.5f), kotlin.math.abs(ny - 0.5f))
                if (dDiag < 0.14f) diagInk++
                if (dAxial < 0.12f && !inCenter) axialInk++
            }
        }

        val inkRatio = inkCount.toFloat() / totalArea.coerceAtLeast(1)
        if (inkRatio < 0.015f || inkCount < 4) return ' '

        val centerRatio = centerInk.toFloat() / centerArea.coerceAtLeast(1)
        val ringRatio = ringInk.toFloat() / ringArea.coerceAtLeast(1)
        val sectorsActive = sectorHits.count { it }

        // 'O' leaves the center hollow while wrapping around >= 5 angular sectors.
        // 'X' crosses directly through the center along the two diagonals.
        return if (sectorsActive >= 5 && (centerRatio < 0.12f || ringRatio > centerRatio * 1.25f)) {
            'O'
        } else if (centerRatio >= 0.05f && diagInk >= axialInk) {
            'X'
        } else if (sectorsActive >= 6 && centerRatio < ringRatio) {
            'O'
        } else {
            'X'
        }
    }

    private fun mapWorkXToNorm(wx: Int, workW: Int, roi: DrawingPatternVectorizer.NormRect): Int {
        val frac = wx.toFloat() / (workW - 1).coerceAtLeast(1)
        return (roi.left + frac * roi.width()).roundToInt().coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX)
    }

    private fun mapWorkYToNorm(wy: Int, workH: Int, roi: DrawingPatternVectorizer.NormRect): Int {
        val frac = wy.toFloat() / (workH - 1).coerceAtLeast(1)
        return (roi.top + frac * roi.height()).roundToInt().coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX)
    }

    private const val WORK_MAX_EDGE = 210
    val DEFAULT_BOARD_ROI = DrawingPatternVectorizer.NormRect(40, 140, 960, 880)
    private val STRATEGIC_ORDER = intArrayOf(4, 0, 2, 6, 8, 1, 3, 5, 7)
    private val WIN_LINES = arrayOf(
        intArrayOf(0, 1, 2),
        intArrayOf(3, 4, 5),
        intArrayOf(6, 7, 8),
        intArrayOf(0, 3, 6),
        intArrayOf(1, 4, 7),
        intArrayOf(2, 5, 8),
        intArrayOf(0, 4, 8),
        intArrayOf(2, 4, 6),
    )
}
