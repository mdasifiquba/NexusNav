package com.example.mycompose.mouse

import com.example.mycompose.mouse.accessibility.DrawingPatternVectorizer
import com.example.mycompose.mouse.accessibility.ShapeGenerator
import com.example.mycompose.mouse.accessibility.TeachSessionRecorder
import com.example.mycompose.mouse.accessibility.TicTacToeEngine
import com.example.mycompose.mouse.accessibility.UiTreeExtractor
import com.example.mycompose.mouse.auth.RoutineStore
import com.example.mycompose.mouse.live.GeminiLiveProtocol
import com.example.mycompose.mouse.live.GoalSessionTracker
import com.example.mycompose.mouse.live.HttpVisionAgentClient
import android.graphics.Rect
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class PatternAndGameFeaturesTest {

    @Test
    fun ticTacToeBlocksImmediateOpponentWinAndFindsWinningMove() {
        // User ('O') has two in top row (0, 1) and will win at 2 -> AI ('X') must block at 2
        val threatBoard = TicTacToeEngine.parseBoardString("OO  X    ")!!
        val blockMove = TicTacToeEngine.chooseBestMove(threatBoard, aiMark = 'X')
        assertEquals(2, blockMove.cellIndex)
        assertEquals(TicTacToeEngine.MoveReason.BLOCKING_MOVE, blockMove.reason)

        // AI ('X') has two in diagonal (0, 4) -> must win immediately at 8 even if opponent has a threat
        val winBoard = TicTacToeEngine.parseBoardString("XOO X    ")!!
        val winMove = TicTacToeEngine.chooseBestMove(winBoard, aiMark = 'X')
        assertEquals(8, winMove.cellIndex)
        assertEquals(TicTacToeEngine.MoveReason.WINNING_MOVE, winMove.reason)
        assertEquals('X', winMove.winner)
    }

    @Test
    fun ticTacToeDetectsHandDrawnBoxAndMarksFromLuma() {
        val w = 180
        val h = 180
        val luma = IntArray(w * h) { 242 } // light paper background

        fun drawThickLine(x0: Int, y0: Int, x1: Int, y1: Int, thickness: Int = 2) {
            val steps = maxOf(abs(x1 - x0), abs(y1 - y0), 1) * 2
            for (i in 0..steps) {
                val t = i.toFloat() / steps
                val cx = (x0 + (x1 - x0) * t).toInt()
                val cy = (y0 + (y1 - y0) * t).toInt()
                for (dy in -thickness..thickness) {
                    for (dx in -thickness..thickness) {
                        val px = (cx + dx).coerceIn(0, w - 1)
                        val py = (cy + dy).coerceIn(0, h - 1)
                        luma[py * w + px] = 20
                    }
                }
            }
        }

        // Draw outer box + 3x3 inner grid lines (15..165)
        drawThickLine(15, 15, 165, 15, 1)
        drawThickLine(15, 165, 165, 165, 1)
        drawThickLine(15, 15, 15, 165, 1)
        drawThickLine(165, 15, 165, 165, 1)
        drawThickLine(65, 15, 65, 165, 1)
        drawThickLine(115, 15, 115, 165, 1)
        drawThickLine(15, 65, 165, 65, 1)
        drawThickLine(15, 115, 165, 115, 1)

        // Draw 'O' in top-left cell (center 40,40)
        for (deg in 0..360 step 4) {
            val rad = Math.toRadians(deg.toDouble())
            val px = (40 + cos(rad) * 14).toInt()
            val py = (40 + sin(rad) * 14).toInt()
            for (dy in -1..1) for (dx in -1..1) {
                luma[(py + dy) * w + (px + dx)] = 20
            }
        }
        // Draw 'O' in top-middle cell (center 90,40)
        for (deg in 0..360 step 4) {
            val rad = Math.toRadians(deg.toDouble())
            val px = (90 + cos(rad) * 14).toInt()
            val py = (40 + sin(rad) * 14).toInt()
            for (dy in -1..1) for (dx in -1..1) {
                luma[(py + dy) * w + (px + dx)] = 20
            }
        }
        // Draw 'X' in center cell (center 90,90)
        drawThickLine(76, 76, 104, 104, 1)
        drawThickLine(104, 76, 76, 104, 1)

        val detection = TicTacToeEngine.detectBoardFromLuma(luma, w, h)
        assertNotNull(detection)
        val board = detection!!.board
        assertEquals('O', board[0])
        assertEquals('O', board[1])
        assertEquals(' ', board[2])
        assertEquals('X', board[4])

        // Minimax must immediately block top-right cell (index 2)
        val best = TicTacToeEngine.chooseBestMove(board, 'X')
        assertEquals(2, best.cellIndex)
        assertEquals(TicTacToeEngine.MoveReason.BLOCKING_MOVE, best.reason)

        val markStrokes = TicTacToeEngine.buildMarkStrokes('X', detection.cellRectsNorm[best.cellIndex], 1080, 2400)
        assertEquals(2, markStrokes.size)
        assertTrue(markStrokes.flatMap { it.points }.all { (x, y) ->
            x in 0..GeminiLiveProtocol.NORMALIZED_MAX && y in 0..GeminiLiveProtocol.NORMALIZED_MAX
        })
    }

    @Test
    fun vectorizerExtractsCleanStrokesFromShadedPaperSketchAndPreservesAspectRatio() {
        val w = 160
        val h = 160
        // Simulate uneven paper shading gradient (like camera photo of pencil sketch)
        val luma = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            (215 - (x + y) / 6).coerceIn(140, 235)
        }

        // Draw a shaded-paper pencil circle + vertical stem (lollipop/tree outline)
        val cx = 80
        val cy = 58
        for (deg in 0..360 step 2) {
            val rad = Math.toRadians(deg.toDouble())
            val px = (cx + cos(rad) * 30).toInt()
            val py = (cy + sin(rad) * 30).toInt()
            for (dy in -1..1) for (dx in -1..1) {
                val ix = (px + dx).coerceIn(0, w - 1)
                val iy = (py + dy).coerceIn(0, h - 1)
                luma[iy * w + ix] = (luma[iy * w + ix] - 75).coerceAtLeast(10)
            }
        }
        for (y in 88..135) {
            for (dx in -1..1) {
                luma[y * w + (cx + dx)] = (luma[y * w + (cx + dx)] - 75).coerceAtLeast(10)
            }
        }

        val res = DrawingPatternVectorizer.extractFromLuma(
            luma = luma,
            width = w,
            height = h,
            dstBoundsNorm = DrawingPatternVectorizer.NormRect(150, 250, 850, 750),
            screenWidth = 1080,
            screenHeight = 2400,
        )
        assertTrue("Expected extracted strokes, got ${res.strokes.size}", res.strokes.isNotEmpty())
        assertTrue("Expected multiple keypoints", res.sourcePointCount >= 6)
        assertTrue(
            res.strokes.flatMap { it.points }.all { (x, y) ->
                x in 150..850 && y in 250..750
            },
        )
    }

    @Test
    fun shapeGeneratorKeepsCircleCircularOnTallScreen() {
        val circle = ShapeGenerator.generate("circle", 500, 500, 300, screenWidth = 1080, screenHeight = 2400)!!
        val pts = circle.strokes.first().points
        val minX = pts.minOf { it.first }
        val maxX = pts.maxOf { it.first }
        val minY = pts.minOf { it.second }
        val maxY = pts.maxOf { it.second }
        val pxW = ((maxX - minX) / 1000f) * 1079f
        val pxH = ((maxY - minY) / 1000f) * 2399f
        val ratio = pxW / pxH
        assertTrue("Expected near 1.0 pixel aspect ratio, got $ratio", hypot(ratio - 1f, 0f) < 0.08f)
    }

    @Test
    fun teachSessionRecorderCapturesAndCompactsDemonstrations() {
        var now = 1000L
        val recorder = TeachSessionRecorder(clockMs = { now })
        recorder.start("Star Pattern")
        recorder.recordAppSwitch("com.example.draw", "DrawApp")
        now += 500L
        recorder.recordUiTap("Pencil", 120, 910)
        now += 200L
        recorder.recordStrokes(listOf(listOf(200 to 200, 400 to 400)), smooth = false)
        now += 100L
        recorder.recordStrokes(listOf(listOf(400 to 400, 600 to 200)), smooth = false)

        val (title, steps) = recorder.finish()
        assertEquals("Star Pattern", title)
        // Consecutive DrawStrokes with matching smooth flag merge into 1 DrawStrokes step
        assertTrue(steps.any { it is RoutineStore.RecordedStep.OpenApp && it.appName == "DrawApp" })
        assertTrue(steps.any { it is RoutineStore.RecordedStep.TapElement && it.label == "Pencil" })
        val drawSteps = steps.filterIsInstance<RoutineStore.RecordedStep.DrawStrokes>()
        assertEquals(1, drawSteps.size)
        assertEquals(2, drawSteps[0].strokes.size)
        val summary = TeachSessionRecorder.summarizeSteps(steps)
        assertTrue(summary.contains("Open DrawApp"))
        assertTrue(summary.contains("Tap 'Pencil'"))
    }

    @Test
    fun uiTreeSnapshotTracksSemanticStatesAndGoalTrackerDetectsStuckLoops() {
        val snap1 = UiTreeExtractor.Snapshot(
            focusedApp = "com.whatsapp",
            elements = listOf(
                UiTreeExtractor.ElementInfo(
                    index = 1,
                    role = "btn",
                    label = "",
                    normX = 910,
                    normY = 880,
                    clickable = true,
                    editable = false,
                    focused = false,
                    bounds = Rect(900, 2000, 1020, 2120),
                    viewId = "send_button",
                ),
                UiTreeExtractor.ElementInfo(
                    index = 2,
                    role = "toggle",
                    label = "Dark theme",
                    normX = 500,
                    normY = 400,
                    clickable = true,
                    editable = false,
                    focused = false,
                    bounds = Rect(100, 800, 900, 950),
                    checked = false,
                ),
            ),
        )
        val snap2 = snap1.copy(
            elements = listOf(
                snap1.elements[0],
                snap1.elements[1].copy(checked = true),
            ),
        )
        assertNotEquals(snap1.stateSignature, snap2.stateSignature)
        assertEquals(1, snap1.findBestMatch("send")?.index)
        assertTrue(snap2.toCompactSummary().contains("[checked]"))
        assertTrue(snap1.toCompactSummary().contains("id:send_button"))

        val tracker = GoalSessionTracker("Send message")
        tracker.observePreTurn(snap1)
        val tapCall = GeminiLiveProtocol.ToolCallRequest("c1", "tap", JSONObject().put("x", 910).put("y", 880))
        tracker.recordOutcome(tapCall, GeminiLiveProtocol.ValidatedAction.Tap(910, 880, null), true, "Tapped", snap1)
        // Same screen observed twice in a row -> triggers STUCK RECOVERY hint
        tracker.observePreTurn(snap1)
        tracker.observePreTurn(snap1)
        val hint = tracker.buildSteeringHint(snap1)
        assertNotNull(hint)
        assertTrue(hint!!.contains("STUCK RECOVERY"))

        assertEquals(
            "gemini-2.5-flash",
            HttpVisionAgentClient.resolveGeminiPlannerModel("gemini-2.5-flash-native-audio-preview-12-2025"),
        )
    }
}
