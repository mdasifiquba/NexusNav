package com.example.mycompose.mouse.accessibility

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.example.mycompose.mouse.accessibility.CharacterAvatarDrawer.Companion.VIEWBOX_H
import com.example.mycompose.mouse.accessibility.CharacterAvatarDrawer.Companion.VIEWBOX_W
import com.example.mycompose.mouse.accessibility.CharacterAvatarDrawer.Companion.blendColors
import com.example.mycompose.mouse.accessibility.CharacterAvatarDrawer.Companion.lerp
import com.example.mycompose.mouse.accessibility.CharacterAvatarDrawer.Companion.solveElbow
import com.example.mycompose.mouse.accessibility.CharacterAvatarDrawer.Companion.withAlpha
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Shared cartoon-realistic Aladdin-style Genie renderer with damped spring inertia lag,
 * mood-reactive poses (Thinking, Dragging, Celebrating), 2-bone articulated arm gestures,
 * vowel-shaped lip-sync (O / A / E), multi-wave smoke tail, and finger-snap burst.
 */
internal class GenieCharacterDrawer : CharacterAvatarDrawer {

    private var cachedTint: Int? = null
    private var skinHighlight = 0
    private var skinMid = 0
    private var skinShadow = 0
    private var smokeLight = 0
    private var smokeMid = 0
    private var smokeDark = 0

    private var headShader: Shader? = null
    private var torsoShader: Shader? = null
    private var smokeShader: Shader? = null
    private val goldShader = LinearGradient(
        0f, 38f, 88f, 70f,
        intArrayOf(0xFFFFF199.toInt(), 0xFFFFCA28.toInt(), 0xFFC77800.toInt()),
        floatArrayOf(0f, 0.48f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val sashShader = LinearGradient(
        46f, 62f, 66f, 70f,
        intArrayOf(0xFFFF526B.toInt(), 0xFFD81B43.toInt(), 0xFF8C0D2A.toInt()),
        floatArrayOf(0f, 0.55f, 1f),
        Shader.TileMode.CLAMP,
    )

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF0A1633.toInt()
    }
    private val hairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF131932.toInt()
    }
    private val browPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.75f
        strokeCap = Paint.Cap.ROUND
        color = 0xFF0D132B.toInt()
    }
    private val scleraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFDFEFF.toInt()
    }
    private val irisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF1A438A.toInt()
    }
    private val pupilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF0A0F1F.toInt()
    }
    private val catchlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xF2FFFFFF.toInt()
    }
    private val cheekPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x2DFF7597
    }
    private val mouthFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF280D1B.toInt()
    }
    private val teethPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xF5FFFFFF.toInt()
    }
    private val tonguePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFF6E8D.toInt()
    }
    private val lipStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF0F1836.toInt()
    }
    private val lipSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.75f
        strokeCap = Paint.Cap.ROUND
        color = 0x66FFFFFF
    }

    private val workPath = Path()
    private val mouthPath = Path()
    private val snapStarPath = Path()
    private val elbowTmp = PointF()

    private fun ensurePalette(fillColor: Int) {
        if (cachedTint == fillColor) return
        cachedTint = fillColor

        val base = if (fillColor == Color.WHITE) 0xFF54B6FF.toInt() else blendColors(0xFF238BFF.toInt(), fillColor, 0.45f)
        skinHighlight = blendColors(base, Color.WHITE, 0.44f)
        skinMid = base
        skinShadow = blendColors(base, 0xFF0A1D56.toInt(), 0.56f)

        smokeLight = blendColors(skinHighlight, 0xFF8FF7FF.toInt(), 0.5f)
        smokeMid = blendColors(skinMid, 0xFF33B5FF.toInt(), 0.45f)
        smokeDark = blendColors(skinShadow, 0xFF15459E.toInt(), 0.4f)

        headShader = RadialGradient(
            51.5f, 21.5f, 19.5f,
            intArrayOf(skinHighlight, skinMid, skinShadow),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP,
        )
        torsoShader = RadialGradient(
            51f, 48f, 25f,
            intArrayOf(skinHighlight, skinMid, skinShadow),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        smokeShader = LinearGradient(
            52f, 66f, 66f, 108f,
            intArrayOf(
                withAlpha(smokeMid, 240),
                withAlpha(smokeLight, 210),
                withAlpha(smokeDark, 145),
                withAlpha(smokeLight, 40),
            ),
            floatArrayOf(0f, 0.35f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas, width: Float, height: Float, state: CharacterAvatarState) {
        if (width <= 0f || height <= 0f) return
        ensurePalette(state.fillColor)

        val phase = state.idlePhase
        val speech = state.speechLevel.coerceIn(0f, 1f)
        val snap = state.snapAmount.coerceIn(0f, 1f)
        val move = state.moveAmount.coerceIn(0f, 1f)
        val velLagX = (-state.springVelocityX * 2.8f).coerceIn(-8f, 8f)
        val velLagY = (-state.springVelocityY * 1.8f).coerceIn(-5f, 5f)
        val celebrateJump = if (state.mood == CharacterMood.CELEBRATING) abs(sin(phase * 4.5f)) * 3.4f else 0f

        val bobX = cos(phase) * 1.15f + snap * 3.0f
        val bobY = sin(phase * 1.5f) * 1.9f - snap * 1.4f - celebrateJump
        val moodLean = when (state.mood) {
            CharacterMood.THINKING -> 3.6f
            CharacterMood.DRAGGING -> 6.0f
            CharacterMood.CELEBRATING -> -2.5f + sin(phase * 4f) * 3.0f
            else -> 0f
        }
        val bodyLean = -move * 6.2f + snap * 4.5f + sin(phase - 0.35f) * 2.1f + moodLean + velLagX * 0.45f
        val chestBreath = 1f + sin(phase * 1.5f) * 0.022f + speech * 0.032f +
            (if (state.mood == CharacterMood.CELEBRATING) 0.045f else 0f)

        canvas.save()
        canvas.scale(width / VIEWBOX_W, height / VIEWBOX_H)

        canvas.save()
        canvas.translate(bobX * 0.6f, bobY * 0.7f)
        canvas.rotate(bodyLean * 0.55f, 56f, 66f)
        drawSmokeTail(canvas, state, speech, move, velLagX, velLagY)
        canvas.restore()

        canvas.save()
        canvas.translate(bobX, bobY)
        canvas.rotate(bodyLean, 56f, 64f)

        drawBackArm(canvas, state, speech, move, snap)

        canvas.save()
        canvas.scale(chestBreath, 1f + (chestBreath - 1f) * 0.6f, 56f, 54f)
        drawTorsoAndSash(canvas)
        canvas.restore()

        val moodHeadNod = when (state.mood) {
            CharacterMood.THINKING -> 7.5f + sin(phase * 2.2f) * 1.6f
            CharacterMood.CELEBRATING -> -5.5f + sin(phase * 5.5f) * 4.0f
            CharacterMood.LISTENING -> -4.2f
            else -> 0f
        }
        val headNod = sin(phase * 1.5f - 0.75f) * 2.6f +
            speech * sin(phase * 5.4f) * 3.8f +
            moodHeadNod +
            state.lookX * 2.6f
        canvas.save()
        canvas.rotate(headNod, 56f, 40f)
        drawHeadAndFace(canvas, state, speech, snap, headNod, velLagX)
        canvas.restore()

        drawFrontActionArm(canvas, state, speech, move, snap)
        canvas.restore()

        if (state.mood == CharacterMood.THINKING) {
            drawThinkingSparkles(canvas, phase)
        } else if (state.mood == CharacterMood.CELEBRATING) {
            drawCelebrationAura(canvas, phase)
        }

        if (snap > 0.05f) {
            drawSnapMagicFlash(canvas, 14f, 44f, snap)
        }

        canvas.restore()
    }

    private fun drawSmokeTail(
        canvas: Canvas,
        state: CharacterAvatarState,
        speech: Float,
        move: Float,
        velLagX: Float,
        velLagY: Float,
    ) {
        val p = state.idlePhase
        val wave1 = sin(p * 1.8f) * (3.8f + speech * 1.8f) + move * 9.5f + velLagX
        val wave2 = cos(p * 2.5f - 0.8f) * 3.0f + move * 4.0f + velLagX * 0.6f
        val wave3 = sin(p * 3.2f - 1.4f) * 1.8f
        val tailTipY = 109.8f + velLagY * 0.5f

        if (state.glowHalo) {
            fillPaint.shader = null
            fillPaint.color = withAlpha(smokeLight, 50)
            workPath.reset()
            workPath.moveTo(46.5f, 67f)
            workPath.cubicTo(44.5f, 80f, 67f + wave1 * 0.6f, 85f, 64f + wave1, tailTipY - 1.5f)
            workPath.cubicTo(75f + wave1, 93f, 61f + wave2, 82f, 65.5f, 67f)
            workPath.close()
            canvas.drawPath(workPath, fillPaint)
        }

        fillPaint.shader = smokeShader
        workPath.reset()
        workPath.moveTo(48.5f, 67.5f)
        workPath.cubicTo(
            47.2f, 77.5f,
            63.8f + wave1 * 0.45f, 82.5f,
            56.5f + wave1 * 0.78f + wave3, 94.5f,
        )
        workPath.cubicTo(
            52.2f + wave1 * 0.88f, 101f,
            62.5f + wave1, 105f,
            66.8f + wave1 + wave3 * 0.6f, tailTipY,
        )
        workPath.cubicTo(
            71.0f + wave1 * 0.85f, 101.5f,
            61.5f + wave2 * 0.7f, 94.5f,
            66.5f + wave1 * 0.35f, 84.5f,
        )
        workPath.cubicTo(
            70.8f + wave1 * 0.2f, 76.5f,
            63.5f, 71.5f,
            63.5f, 67.5f,
        )
        workPath.close()
        canvas.drawPath(workPath, fillPaint)

        fillPaint.shader = null
        strokePaint.color = withAlpha(Color.WHITE, 155)
        strokePaint.strokeWidth = 1.65f
        workPath.reset()
        workPath.moveTo(55.5f, 69.5f)
        workPath.cubicTo(
            56.8f, 77f,
            64.8f + wave1 * 0.4f, 83f,
            59.5f + wave1 * 0.7f + wave3 * 0.5f, 95.5f,
        )
        canvas.drawPath(workPath, strokePaint)

        fillPaint.color = withAlpha(smokeLight, 140)
        canvas.drawCircle(46.5f + wave2 * 0.65f, 87.5f + sin(p * 2f) * 1.4f, 2.3f, fillPaint)
        canvas.drawCircle(72.5f + wave1 * 0.55f, 92.0f + cos(p * 2.2f) * 1.5f, 1.9f, fillPaint)
        canvas.drawCircle(57.5f + wave1 * 0.82f, 104.5f, 1.4f, fillPaint)
    }

    private fun drawBackArm(
        canvas: Canvas,
        state: CharacterAvatarState,
        speech: Float,
        move: Float,
        snap: Float,
    ) {
        val p = state.idlePhase
        val sx = 69.5f
        val sy = 44.5f

        val (targetHx, targetHy) = when {
            state.mood == CharacterMood.CELEBRATING ->
                (85.5f + cos(p * 5f) * 2.5f) to (18.5f + sin(p * 5f) * 2.2f)
            state.mood == CharacterMood.THINKING ->
                74.0f to (60.5f + sin(p * 2f) * 1.2f)
            state.mood == CharacterMood.DRAGGING ->
                24.0f to (52.5f + sin(p * 3f) * 1.5f)
            else -> {
                val idleHx = 87.5f + cos(p * 1.6f) * 2.8f + speech * cos(p * 4.1f) * 3.2f
                val idleHy = 41.5f + sin(p * 2.0f) * 4.2f - speech * (4.5f + sin(p * 4.5f) * 2.5f)
                (lerp(idleHx, 91.5f, move) + snap * 2.5f) to (lerp(idleHy, 55.0f, move) - snap * 3.0f)
            }
        }

        val bend = if (state.mood == CharacterMood.DRAGGING) -1f else 1f
        solveElbow(sx, sy, targetHx, targetHy, len1 = 13.5f, len2 = 13.0f, bendSign = bend, out = elbowTmp)
        drawArticulatedArm(canvas, sx, sy, elbowTmp.x, elbowTmp.y, targetHx, targetHy, upperR = 3.3f, wristR = 2.6f)

        val foreAngle = Math.toDegrees(atan2((targetHy - elbowTmp.y).toDouble(), (targetHx - elbowTmp.x).toDouble())).toFloat()
        canvas.save()
        canvas.translate(targetHx, targetHy)
        canvas.rotate(foreAngle + 90f)
        drawGoldBracer(canvas)
        fillPaint.shader = headShader
        workPath.reset()
        workPath.moveTo(-2.5f, -1.8f)
        workPath.cubicTo(-4.3f, -5.6f, -2.5f, -8.6f, -1.2f, -6.2f)
        workPath.lineTo(-0.8f, -10.4f)
        workPath.lineTo(0.8f, -11.0f)
        workPath.lineTo(2.4f, -9.8f)
        workPath.lineTo(3.5f, -7.2f)
        workPath.cubicTo(3.8f, -4.2f, 2.8f, -2.2f, 2.5f, -1.8f)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)
        canvas.restore()
    }

    private fun drawFrontActionArm(
        canvas: Canvas,
        state: CharacterAvatarState,
        speech: Float,
        move: Float,
        snap: Float,
    ) {
        val p = state.idlePhase
        val sx = 42.5f
        val sy = 44.5f
        val actionWeight = maxOf(move, snap).coerceIn(0f, 1f)

        val (hx, hy, pointHand) = when {
            actionWeight > 0.2f -> Triple(
                lerp(24.5f, 17.0f, actionWeight),
                lerp(47.0f, 44.5f, actionWeight),
                true,
            )
            state.mood == CharacterMood.THINKING -> Triple(
                49.5f + cos(p * 3.0f) * 1.1f,
                39.5f + sin(p * 3.4f) * 1.4f,
                false,
            )
            state.mood == CharacterMood.CELEBRATING -> Triple(
                25.5f + cos(p * 5f) * 2.4f,
                19.5f + sin(p * 5f) * 2.2f,
                false,
            )
            state.mood == CharacterMood.DRAGGING -> Triple(
                18.5f,
                45.0f + sin(p * 3f) * 1.4f,
                true,
            )
            else -> Triple(
                24.5f + cos(p * 1.4f + 0.8f) * 2.4f - speech * 2.2f,
                47.0f + sin(p * 2.1f + 1.1f) * 4.0f - speech * (3.8f + cos(p * 4.3f) * 2.2f),
                false,
            )
        }

        solveElbow(sx, sy, hx, hy, len1 = 13.5f, len2 = 13.0f, bendSign = -1f, out = elbowTmp)
        drawArticulatedArm(canvas, sx, sy, elbowTmp.x, elbowTmp.y, hx, hy, upperR = 3.3f, wristR = 2.6f)

        val foreAngle = Math.toDegrees(atan2((hy - elbowTmp.y).toDouble(), (hx - elbowTmp.x).toDouble())).toFloat()
        canvas.save()
        canvas.translate(hx, hy)
        canvas.rotate(if (pointHand) lerp(foreAngle + 90f, 0f, actionWeight.coerceAtLeast(0.85f)) else foreAngle + 90f)

        if (pointHand) {
            canvas.save()
            canvas.translate(2.6f, 0.2f)
            canvas.rotate(90f)
            drawGoldBracer(canvas)
            canvas.restore()

            fillPaint.shader = headShader
            workPath.reset()
            if (snap > 0.12f) {
                workPath.moveTo(1.8f, -2.2f)
                workPath.lineTo(-2.8f, -5.0f)
                workPath.lineTo(-1.3f, -1.4f)
                workPath.lineTo(-3.8f, -0.2f)
                workPath.lineTo(-0.7f, 1.5f)
                workPath.lineTo(-2.1f, 3.8f)
                workPath.cubicTo(0.8f, 3.9f, 2.4f, 2.2f, 2.1f, 0.4f)
                workPath.close()
            } else {
                workPath.moveTo(1.8f, -2.4f)
                workPath.cubicTo(0.0f, -5.2f, -2.4f, -4.2f, -1.3f, -1.8f)
                workPath.lineTo(-4.3f, -0.8f)
                workPath.lineTo(-1.6f, 1.1f)
                workPath.lineTo(-2.4f, 3.0f)
                workPath.cubicTo(0.2f, 3.8f, 2.3f, 2.4f, 2.1f, 0.5f)
                workPath.close()
            }
            canvas.drawPath(workPath, fillPaint)
            canvas.drawPath(workPath, outlinePaint)
        } else {
            drawGoldBracer(canvas)
            fillPaint.shader = headShader
            workPath.reset()
            workPath.moveTo(-2.3f, -1.6f)
            workPath.cubicTo(-3.8f, -5.0f, -2.0f, -7.8f, -0.8f, -5.6f)
            workPath.lineTo(-0.3f, -9.2f)
            workPath.lineTo(1.3f, -9.5f)
            workPath.lineTo(2.7f, -7.6f)
            workPath.cubicTo(3.2f, -4.5f, 2.4f, -2.2f, 2.2f, -1.6f)
            workPath.close()
            canvas.drawPath(workPath, fillPaint)
            canvas.drawPath(workPath, outlinePaint)
        }
        canvas.restore()
    }

    private fun drawArticulatedArm(
        canvas: Canvas,
        sx: Float,
        sy: Float,
        ex: Float,
        ey: Float,
        hx: Float,
        hy: Float,
        upperR: Float,
        wristR: Float,
    ) {
        val dx1 = ex - sx
        val dy1 = ey - sy
        val d1 = hypot(dx1, dy1).coerceAtLeast(1f)
        val nx1 = -dy1 / d1
        val ny1 = dx1 / d1

        val dx2 = hx - ex
        val dy2 = hy - ey
        val d2 = hypot(dx2, dy2).coerceAtLeast(1f)
        val nx2 = -dy2 / d2
        val ny2 = dx2 / d2

        val mx = (nx1 + nx2) * 0.5f
        val my = (ny1 + ny2) * 0.5f
        val elbowR = (upperR + wristR) * 0.52f

        fillPaint.shader = torsoShader
        workPath.reset()
        workPath.moveTo(sx + nx1 * upperR, sy + ny1 * upperR)
        workPath.quadTo(ex + mx * elbowR, ey + my * elbowR, hx + nx2 * wristR, hy + ny2 * wristR)
        workPath.lineTo(hx - nx2 * wristR, hy - ny2 * wristR)
        workPath.quadTo(ex - mx * elbowR, ey - my * elbowR, sx - nx1 * upperR, sy - ny1 * upperR)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)
    }

    private fun drawGoldBracer(canvas: Canvas) {
        fillPaint.shader = goldShader
        canvas.drawRoundRect(RectF(-3.2f, -1.9f, 3.2f, 2.1f), 1.3f, 1.3f, fillPaint)
        canvas.drawRoundRect(RectF(-3.2f, -1.9f, 3.2f, 2.1f), 1.3f, 1.3f, outlinePaint)
    }

    private fun drawTorsoAndSash(canvas: Canvas) {
        fillPaint.shader = torsoShader
        workPath.reset()
        workPath.moveTo(41.5f, 41.5f)
        workPath.cubicTo(48f, 38.5f, 64f, 38.5f, 70.5f, 41.5f)
        workPath.cubicTo(74.5f, 45f, 71.5f, 54.5f, 63.5f, 64.5f)
        workPath.lineTo(48.5f, 64.5f)
        workPath.cubicTo(40.5f, 54.5f, 37.5f, 45f, 41.5f, 41.5f)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)

        strokePaint.color = withAlpha(skinShadow, 150)
        strokePaint.strokeWidth = 1.15f
        workPath.reset()
        workPath.moveTo(45f, 48.5f)
        workPath.quadTo(50f, 51.5f, 55.2f, 49.5f)
        workPath.moveTo(67f, 48.5f)
        workPath.quadTo(62f, 51.5f, 56.8f, 49.5f)
        canvas.drawPath(workPath, strokePaint)

        fillPaint.shader = sashShader
        workPath.reset()
        workPath.moveTo(47.2f, 62.5f)
        workPath.quadTo(56f, 64.5f, 64.8f, 62.5f)
        workPath.lineTo(64.2f, 68.5f)
        workPath.quadTo(56f, 70.5f, 47.8f, 68.5f)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)

        fillPaint.shader = goldShader
        canvas.drawRoundRect(RectF(47.4f, 61.8f, 64.6f, 63.8f), 1f, 1f, fillPaint)
    }

    private fun drawHeadAndFace(
        canvas: Canvas,
        state: CharacterAvatarState,
        speechBoost: Float,
        snap: Float,
        headNod: Float,
        velLagX: Float,
    ) {
        val ponytailSwing = sin(state.idlePhase * 2.0f - 0.9f) * 3.0f + state.moveAmount * 6.0f - headNod * 0.45f + velLagX * 0.5f

        fillPaint.shader = torsoShader
        canvas.drawRoundRect(RectF(51.5f, 34f, 60.5f, 42f), 3f, 3f, fillPaint)

        fillPaint.shader = null
        workPath.reset()
        workPath.moveTo(55f, 13.5f)
        workPath.cubicTo(58f, 5.2f, 69f + ponytailSwing, 4.2f, 74f + ponytailSwing, 12.5f)
        workPath.cubicTo(70f + ponytailSwing * 0.6f, 11.5f, 64f, 12.5f, 59.5f, 15.5f)
        workPath.close()
        canvas.drawPath(workPath, hairPaint)

        fillPaint.shader = goldShader
        canvas.drawOval(RectF(54.8f, 10.6f, 60.8f, 14.4f), fillPaint)

        fillPaint.shader = headShader
        canvas.drawOval(RectF(64.5f, 22.5f, 69.2f, 29.0f), fillPaint)
        canvas.drawOval(RectF(64.5f, 22.5f, 69.2f, 29.0f), outlinePaint)

        strokePaint.shader = goldShader
        strokePaint.strokeWidth = 1.6f
        canvas.drawCircle(67.2f - headNod * 0.12f, 30.2f, 2.3f, strokePaint)
        strokePaint.shader = null

        fillPaint.shader = headShader
        workPath.reset()
        workPath.moveTo(45.2f, 22.5f)
        workPath.cubicTo(45.0f, 13.8f, 51.0f, 11.2f, 56.4f, 11.4f)
        workPath.cubicTo(62.8f, 11.6f, 66.8f, 16.0f, 66.6f, 23.2f)
        workPath.cubicTo(66.4f, 30.8f, 62.6f, 37.8f, 55.4f, 38.4f)
        workPath.cubicTo(48.8f, 38.6f, 45.4f, 31.2f, 45.2f, 22.5f)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)

        fillPaint.shader = null
        canvas.drawOval(RectF(46.8f, 26.8f, 51.2f, 29.8f), cheekPaint)
        canvas.drawOval(RectF(59.6f, 26.8f, 63.8f, 29.8f), cheekPaint)

        val moodLookX = if (state.mood == CharacterMood.THINKING) 0.75f else state.lookX
        val moodLookY = if (state.mood == CharacterMood.THINKING) -0.65f else state.lookY
        val eyeCenterY = 23.2f + moodLookY * 0.6f
        val leftEyeX = 50.6f + moodLookX * 0.75f
        val rightEyeX = 59.8f + moodLookX * 0.75f
        val openness = (1f - state.blinkAmount).coerceIn(0f, 1f)

        val browLift = -(speechBoost * 1.65f + snap * 1.8f + if (state.listening) 0.9f else 0f)
        val rightBrowSkew = if (state.mood == CharacterMood.THINKING) -1.3f else 0f
        workPath.reset()
        workPath.moveTo(47.2f, 19.2f + browLift)
        workPath.quadTo(50.5f, 17.2f + browLift, 53.6f, 19.0f + browLift)
        workPath.moveTo(56.8f, 19.0f + browLift + rightBrowSkew)
        workPath.quadTo(59.8f, 17.1f + browLift + rightBrowSkew, 63.0f, 19.1f + browLift + rightBrowSkew * 0.4f)
        canvas.drawPath(workPath, browPaint)

        if (state.mood == CharacterMood.CELEBRATING) {
            // Happy joyful crescent squint eyes
            workPath.reset()
            workPath.moveTo(leftEyeX - 2.6f, eyeCenterY + 0.4f)
            workPath.quadTo(leftEyeX, eyeCenterY - 2.1f, leftEyeX + 2.6f, eyeCenterY + 0.4f)
            workPath.moveTo(rightEyeX - 2.6f, eyeCenterY + 0.4f)
            workPath.quadTo(rightEyeX, eyeCenterY - 2.1f, rightEyeX + 2.6f, eyeCenterY + 0.4f)
            canvas.drawPath(workPath, outlinePaint)
        } else if (openness < 0.25f) {
            workPath.reset()
            workPath.moveTo(leftEyeX - 2.6f, eyeCenterY + 0.3f)
            workPath.quadTo(leftEyeX, eyeCenterY + 1.8f, leftEyeX + 2.6f, eyeCenterY + 0.3f)
            workPath.moveTo(rightEyeX - 2.6f, eyeCenterY + 0.3f)
            workPath.quadTo(rightEyeX, eyeCenterY + 1.8f, rightEyeX + 2.6f, eyeCenterY + 0.3f)
            canvas.drawPath(workPath, outlinePaint)
        } else {
            val eyeHalfH = 2.75f * openness
            val eyeHalfW = 2.75f
            val leftRect = RectF(leftEyeX - eyeHalfW, eyeCenterY - eyeHalfH, leftEyeX + eyeHalfW, eyeCenterY + eyeHalfH)
            val rightRect = RectF(rightEyeX - eyeHalfW, eyeCenterY - eyeHalfH, rightEyeX + eyeHalfW, eyeCenterY + eyeHalfH)
            canvas.drawOval(leftRect, scleraPaint)
            canvas.drawOval(rightRect, scleraPaint)

            val gazeX = moodLookX.coerceIn(-1.2f, 1.2f) * 0.8f
            val gazeY = moodLookY.coerceIn(-1f, 1f) * 0.6f
            val irisR = 1.55f * openness.coerceAtLeast(0.65f)
            canvas.drawCircle(leftEyeX + gazeX, eyeCenterY + gazeY, irisR, irisPaint)
            canvas.drawCircle(rightEyeX + gazeX, eyeCenterY + gazeY, irisR, irisPaint)

            val pupilR = 0.92f * openness.coerceAtLeast(0.65f)
            canvas.drawCircle(leftEyeX + gazeX, eyeCenterY + gazeY, pupilR, pupilPaint)
            canvas.drawCircle(rightEyeX + gazeX, eyeCenterY + gazeY, pupilR, pupilPaint)

            if (openness > 0.5f) {
                canvas.drawCircle(leftEyeX + gazeX - 0.45f, eyeCenterY + gazeY - 0.55f, 0.52f, catchlightPaint)
                canvas.drawCircle(rightEyeX + gazeX - 0.45f, eyeCenterY + gazeY - 0.55f, 0.52f, catchlightPaint)
            }
            canvas.drawOval(leftRect, outlinePaint)
            canvas.drawOval(rightRect, outlinePaint)
        }

        val noseX = 54.4f + moodLookX * 0.45f
        val noseY = 26.2f + moodLookY * 0.35f
        fillPaint.shader = null
        fillPaint.color = skinHighlight
        canvas.drawCircle(noseX - 0.8f, noseY + 0.8f, 1.4f, fillPaint)
        workPath.reset()
        workPath.moveTo(noseX + 0.5f, noseY - 2.6f)
        workPath.cubicTo(noseX - 2.6f, noseY + 0.6f, noseX - 2.2f, noseY + 2.4f, noseX + 1.0f, noseY + 2.1f)
        canvas.drawPath(workPath, outlinePaint)

        drawAnimatedMouth(canvas, state, speechBoost)

        workPath.reset()
        workPath.moveTo(52.6f, 36.2f)
        workPath.cubicTo(52.8f, 40.5f, 54.6f, 42.4f, 57.5f, 40.8f)
        workPath.cubicTo(56.2f, 39.8f, 56.2f, 37.8f, 56.8f, 36.2f)
        workPath.close()
        canvas.drawPath(workPath, hairPaint)
    }

    private fun drawAnimatedMouth(canvas: Canvas, state: CharacterAvatarState, speechBoost: Float) {
        val mx = 54.8f + state.lookX * 0.4f
        val my = 32.3f + state.lookY * 0.3f
        val celebrateOpen = if (state.mood == CharacterMood.CELEBRATING) 0.55f else 0f
        val openLevel = maxOf(
            speechBoost,
            state.moveAmount * 0.5f,
            state.tapAmount * 0.78f,
            state.snapAmount * 0.65f,
            celebrateOpen,
        ).coerceIn(0f, 1f)

        if (openLevel > 0.08f) {
            // Vowel-shaped formant mouth: 0.0 = rounded "O", 0.5 = open "A", 1.0 = wide "E/I"
            val vowel = if (state.mood == CharacterMood.CELEBRATING) 0.9f else state.speechShape.coerceIn(0f, 1f)
            val widthMult = lerp(0.68f, 1.28f, vowel)
            val heightMult = lerp(1.22f, 0.78f, vowel)
            val halfW = (2.9f + openLevel * 1.45f) * widthMult
            val upperLift = (0.25f + openLevel * 0.35f) * heightMult
            val lowerDepth = (1.05f + openLevel * 2.55f) * heightMult

            mouthPath.reset()
            mouthPath.moveTo(mx - halfW, my - upperLift)
            mouthPath.quadTo(mx, my + upperLift * 0.45f, mx + halfW, my - upperLift)
            mouthPath.cubicTo(
                mx + halfW * 0.85f, my + lowerDepth,
                mx - halfW * 0.85f, my + lowerDepth,
                mx - halfW, my - upperLift,
            )
            mouthPath.close()
            canvas.drawPath(mouthPath, mouthFillPaint)

            canvas.save()
            canvas.clipPath(mouthPath)
            if (openLevel > 0.22f) {
                canvas.drawRect(mx - halfW * 0.82f, my - 0.5f, mx + halfW * 0.82f, my + lowerDepth * 0.34f, teethPaint)
                canvas.drawOval(
                    RectF(mx - halfW * 0.62f, my + lowerDepth * 0.44f, mx + halfW * 0.62f, my + lowerDepth * 1.15f),
                    tonguePaint,
                )
            }
            canvas.restore()

            canvas.drawPath(mouthPath, lipStrokePaint)
            canvas.drawArc(
                RectF(mx - halfW * 0.45f, my + lowerDepth * 0.76f, mx + halfW * 0.45f, my + lowerDepth * 1.1f),
                20f,
                140f,
                false,
                lipSheenPaint,
            )
        } else if (state.mood == CharacterMood.THINKING) {
            // Thoughtful pursed smirk shifted gently to the side
            mouthPath.reset()
            mouthPath.moveTo(mx - 2.2f, my + 0.3f)
            mouthPath.quadTo(mx + 0.6f, my - 0.6f, mx + 3.0f, my + 0.4f)
            canvas.drawPath(mouthPath, lipStrokePaint)
        } else if (state.listening) {
            canvas.drawOval(RectF(mx - 1.55f, my - 0.7f, mx + 1.55f, my + 1.55f), mouthFillPaint)
            canvas.drawOval(RectF(mx - 1.55f, my - 0.7f, mx + 1.55f, my + 1.55f), lipStrokePaint)
        } else {
            mouthPath.reset()
            mouthPath.moveTo(mx - 3.6f, my - 0.3f)
            mouthPath.quadTo(mx, my + 2.0f, mx + 3.6f, my - 0.4f)
            canvas.drawPath(mouthPath, lipStrokePaint)
        }
    }

    private fun drawThinkingSparkles(canvas: Canvas, phase: Float) {
        fillPaint.shader = null
        val orbit = phase * 2.2f
        for (i in 0 until 3) {
            val sx = 72f + i * 5.2f + cos(orbit + i * 1.5f) * 1.6f
            val sy = 15f - i * 4.0f + sin(orbit + i * 1.8f) * 1.4f
            val r = 1.6f + i * 0.65f
            fillPaint.color = withAlpha(0xFFFFE57F.toInt(), 185 + i * 20)
            drawFourPointStar(canvas, sx, sy, r)
        }
    }

    private fun drawCelebrationAura(canvas: Canvas, phase: Float) {
        fillPaint.shader = null
        for (i in 0 until 6) {
            val angle = phase * 2.5f + i * (PI.toFloat() / 3f)
            val sx = 56f + cos(angle) * 34f
            val sy = 36f + sin(angle) * 26f
            val c = if (i % 2 == 0) 0xFFFFE57F.toInt() else smokeLight
            fillPaint.color = withAlpha(c, 215)
            drawFourPointStar(canvas, sx, sy, 3.0f)
        }
    }

    private fun drawSnapMagicFlash(canvas: Canvas, cx: Float, cy: Float, snap: Float) {
        val alpha = (snap * 245f).toInt().coerceIn(0, 255)
        val r = 4.8f + (1f - snap) * 8.2f

        fillPaint.shader = null
        strokePaint.color = withAlpha(0xFFFFE57F.toInt(), alpha)
        strokePaint.strokeWidth = 1.5f
        canvas.drawCircle(cx, cy, r * 1.15f, strokePaint)

        strokePaint.color = withAlpha(smokeLight, (alpha * 0.72f).toInt())
        strokePaint.strokeWidth = 1.0f
        canvas.drawCircle(cx, cy, r * 1.55f, strokePaint)

        val rayIn = r * 0.65f
        val rayOut = r * 1.48f
        for (i in 0 until 5) {
            val angle = (-PI * 0.85) + i * (PI * 0.34)
            canvas.drawLine(
                cx + (cos(angle) * rayIn).toFloat(),
                cy + (sin(angle) * rayIn).toFloat(),
                cx + (cos(angle) * rayOut).toFloat(),
                cy + (sin(angle) * rayOut).toFloat(),
                strokePaint,
            )
        }

        fillPaint.color = withAlpha(0xFFFFE57F.toInt(), alpha)
        drawFourPointStar(canvas, cx, cy, r)
    }

    private fun drawFourPointStar(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val inner = r * 0.25f
        snapStarPath.reset()
        snapStarPath.moveTo(cx, cy - r)
        snapStarPath.lineTo(cx + inner, cy - inner)
        snapStarPath.lineTo(cx + r, cy)
        snapStarPath.lineTo(cx + inner, cy + inner)
        snapStarPath.lineTo(cx, cy + r)
        snapStarPath.lineTo(cx - inner, cy + inner)
        snapStarPath.lineTo(cx - r, cy)
        snapStarPath.lineTo(cx - inner, cy - inner)
        snapStarPath.close()
        canvas.drawPath(snapStarPath, fillPaint)
    }
}
