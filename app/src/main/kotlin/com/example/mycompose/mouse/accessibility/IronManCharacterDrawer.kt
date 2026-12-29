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
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Chibi 3D cartoon-realistic Iron Man avatar with spring-lagged flight banking,
 * mood-reactive poses (Thinking visor scan, Dragging brace, Celebrating victory fist-pump),
 * vowel-modulated vocoder jaw lip-sync, Arc Reactor pulse, and Repulsor Blast recoil.
 */
internal class IronManCharacterDrawer : CharacterAvatarDrawer {

    private var cachedTint: Int? = null
    private var energyCore = 0
    private var energyGlow = 0

    private val helmetRedShader = RadialGradient(
        52f, 14f, 34f,
        intArrayOf(0xFFFF6666.toInt(), 0xFFD41724.toInt(), 0xFF6B0711.toInt()),
        floatArrayOf(0f, 0.56f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val bodyRedShader = LinearGradient(
        34f, 44f, 76f, 102f,
        intArrayOf(0xFFFF5252.toInt(), 0xFFC91422.toInt(), 0xFF640610.toInt()),
        floatArrayOf(0f, 0.52f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val faceplateGoldShader = RadialGradient(
        48f, 22f, 27f,
        intArrayOf(0xFFFFF7BD.toInt(), 0xFFF3BA38.toInt(), 0xFF9A6612.toInt()),
        floatArrayOf(0f, 0.54f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val armorGoldShader = LinearGradient(
        38f, 46f, 74f, 96f,
        intArrayOf(0xFFFFF0A6.toInt(), 0xFFE9AF2E.toInt(), 0xFF8E5B0C.toInt()),
        floatArrayOf(0f, 0.5f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val silverJointShader = LinearGradient(
        32f, 46f, 80f, 72f,
        intArrayOf(0xFFE5EAF0.toInt(), 0xFF7D8798.toInt(), 0xFF282E3A.toInt()),
        floatArrayOf(0f, 0.5f, 1f),
        Shader.TileMode.CLAMP,
    )

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.35f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF21070C.toInt()
    }
    private val seamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f
        strokeCap = Paint.Cap.ROUND
        color = 0x993D0912.toInt()
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f
        strokeCap = Paint.Cap.ROUND
        color = 0x77FFFFFF
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val workPath = Path()
    private val starPath = Path()
    private val elbowTmp = PointF()

    private fun ensureEnergyPalette(fillColor: Int) {
        if (cachedTint == fillColor) return
        cachedTint = fillColor
        val base = when (fillColor) {
            0xFF459DFF.toInt(), Color.WHITE -> 0xFF53EEFF.toInt()
            else -> blendColors(0xFF53EEFF.toInt(), fillColor, 0.6f)
        }
        energyGlow = base
        energyCore = blendColors(base, Color.WHITE, 0.78f)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float, state: CharacterAvatarState) {
        if (width <= 0f || height <= 0f) return
        ensureEnergyPalette(state.fillColor)

        val phase = state.idlePhase
        val speech = state.speechLevel.coerceIn(0f, 1f)
        val snap = state.snapAmount.coerceIn(0f, 1f)
        val move = state.moveAmount.coerceIn(0f, 1f)
        val velLagX = (-state.springVelocityX * 2.4f).coerceIn(-7f, 7f)
        val celebrateBoost = if (state.mood == CharacterMood.CELEBRATING) 0.45f else 0f
        val celebrateJump = if (state.mood == CharacterMood.CELEBRATING) abs(sin(phase * 4.5f)) * 3.0f else 0f
        val reactorPulse = (0.72f + 0.28f * sin(phase * 3f) + speech * 0.35f + snap * 0.45f + celebrateBoost).coerceIn(0.5f, 1.45f)

        val bobX = cos(phase * 1.1f) * 0.85f + snap * 3.4f
        val bobY = sin(phase * 1.6f) * 1.65f - snap * 1.2f - celebrateJump
        val moodLean = when (state.mood) {
            CharacterMood.THINKING -> 3.8f
            CharacterMood.DRAGGING -> 5.8f
            CharacterMood.CELEBRATING -> -3.2f + sin(phase * 4f) * 2.6f
            else -> 0f
        }
        val bodyLean = -move * 6.8f + snap * 4.8f + sin(phase - 0.3f) * 1.6f + moodLean + velLagX * 0.45f

        canvas.save()
        canvas.scale(width / VIEWBOX_W, height / VIEWBOX_H)

        canvas.save()
        canvas.translate(bobX, bobY)
        canvas.rotate(bodyLean, 56f, 66f)

        drawBootThrusters(canvas, state, reactorPulse, move, snap, velLagX)
        drawChibiLegs(canvas, state, move, snap, velLagX)
        drawBackArm(canvas, state, speech, move, snap)
        drawChibiTorso(canvas, state, reactorPulse)
        drawFrontRepulsorArm(canvas, state, speech, move, snap)

        val moodHeadNod = when (state.mood) {
            CharacterMood.THINKING -> 7.0f + sin(phase * 2.0f) * 1.5f
            CharacterMood.CELEBRATING -> -5.0f + sin(phase * 5.2f) * 3.5f
            CharacterMood.LISTENING -> -3.8f
            else -> 0f
        }
        val headNod = sin(phase * 1.6f - 0.65f) * 2.2f +
            speech * sin(phase * 5.0f) * 3.2f +
            moodHeadNod +
            state.lookX * 2.8f
        canvas.save()
        canvas.rotate(headNod, 56f, 46f)
        drawOversizedHelmet(canvas, state, speech, snap)
        canvas.restore()

        canvas.restore()

        if (state.mood == CharacterMood.CELEBRATING) {
            drawCelebrationFlares(canvas, phase)
        }

        if (snap > 0.05f) {
            drawRepulsorBlast(canvas, 14f, 44f, snap)
        }

        canvas.restore()
    }

    private fun drawBootThrusters(
        canvas: Canvas,
        state: CharacterAvatarState,
        pulse: Float,
        move: Float,
        snap: Float,
        velLagX: Float,
    ) {
        val celebrateBoost = if (state.mood == CharacterMood.CELEBRATING) 0.45f else 0f
        val boost = (0.34f + move * 0.68f + snap * 0.45f + celebrateBoost).coerceIn(0.24f, 1.35f)
        val flicker = 0.86f + 0.14f * sin(state.idlePhase * 11f)
        val flameLen = (6.8f + 9.2f * boost) * flicker
        val legSweepX = move * 4.5f + velLagX * 0.45f + sin(state.idlePhase * 1.5f) * 0.9f
        val tuckY = move * 2.2f

        drawJetCone(canvas, 43.5f + legSweepX, 99.0f - tuckY, 46.5f + legSweepX * 1.5f, 99.0f - tuckY + flameLen, boost, pulse)
        drawJetCone(canvas, 68.5f + legSweepX, 99.0f - tuckY, 71.5f + legSweepX * 1.5f, 99.0f - tuckY + flameLen * 0.94f, boost, pulse)
    }

    private fun drawJetCone(
        canvas: Canvas,
        sx: Float,
        sy: Float,
        ex: Float,
        ey: Float,
        boost: Float,
        pulse: Float,
    ) {
        glowPaint.color = withAlpha(energyGlow, (140 * boost).toInt().coerceIn(40, 215))
        workPath.reset()
        workPath.moveTo(sx - 3.3f, sy)
        workPath.lineTo(ex, ey)
        workPath.lineTo(sx + 3.3f, sy)
        workPath.close()
        canvas.drawPath(workPath, glowPaint)

        glowPaint.color = withAlpha(0xFFFFD54F.toInt(), (160 * boost).toInt().coerceIn(45, 225))
        workPath.reset()
        workPath.moveTo(sx - 1.9f, sy)
        workPath.lineTo((sx + ex) * 0.5f, sy + (ey - sy) * 0.66f)
        workPath.lineTo(sx + 1.9f, sy)
        workPath.close()
        canvas.drawPath(workPath, glowPaint)

        glowPaint.color = withAlpha(energyCore, (225 * pulse).toInt().coerceIn(90, 255))
        canvas.drawCircle(sx, sy + 1.0f, 2.05f, glowPaint)
    }

    private fun drawChibiLegs(
        canvas: Canvas,
        state: CharacterAvatarState,
        move: Float,
        snap: Float,
        velLagX: Float,
    ) {
        val hoverStride = sin(state.idlePhase * 1.6f) * 1.2f
        val flightSweep = move * 4.5f + snap * 1.8f + velLagX * 0.45f
        val kneeBendX = -move * 1.8f
        val tuckY = move * 2.2f

        drawSingleChibiLeg(
            canvas = canvas,
            isLeft = true,
            hipX = 48.5f,
            kneeX = 46.0f + hoverStride * 0.4f + kneeBendX + flightSweep * 0.45f,
            footX = 43.5f + hoverStride * 0.7f + flightSweep,
            tuckY = tuckY,
        )
        drawSingleChibiLeg(
            canvas = canvas,
            isLeft = false,
            hipX = 63.5f,
            kneeX = 66.0f - hoverStride * 0.4f + kneeBendX + flightSweep * 0.45f,
            footX = 68.5f - hoverStride * 0.7f + flightSweep,
            tuckY = tuckY * 0.85f,
        )
    }

    private fun drawSingleChibiLeg(
        canvas: Canvas,
        isLeft: Boolean,
        hipX: Float,
        kneeX: Float,
        footX: Float,
        tuckY: Float,
    ) {
        val dir = if (isLeft) -1f else 1f
        val kneeY = 84.0f - tuckY * 0.6f
        val ankleY = 96.5f - tuckY

        fillPaint.shader = bodyRedShader
        workPath.reset()
        workPath.moveTo(hipX - 5.2f, 71.5f)
        workPath.lineTo(hipX + 5.2f, 71.5f)
        workPath.lineTo(kneeX + 5.0f, kneeY)
        workPath.lineTo(kneeX - 5.0f, kneeY)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)

        fillPaint.shader = armorGoldShader
        workPath.reset()
        workPath.moveTo(hipX + dir * 0.5f - 3.0f, 73.2f)
        workPath.lineTo(hipX + dir * 0.5f + 3.0f, 73.2f)
        workPath.lineTo(kneeX + dir * 0.8f + 2.7f, kneeY - 1.2f)
        workPath.lineTo(kneeX + dir * 0.8f - 2.7f, kneeY - 1.2f)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, seamPaint)

        fillPaint.shader = bodyRedShader
        canvas.drawRoundRect(RectF(kneeX - 4.4f, kneeY - 2.2f, kneeX + 4.4f, kneeY + 2.4f), 2.0f, 2.0f, fillPaint)
        fillPaint.shader = armorGoldShader
        canvas.drawRoundRect(RectF(kneeX - 2.4f, kneeY - 1.6f, kneeX + 2.4f, kneeY + 1.8f), 1.0f, 1.0f, fillPaint)

        fillPaint.shader = bodyRedShader
        workPath.reset()
        workPath.moveTo(kneeX - 4.5f, kneeY + 1.2f)
        workPath.lineTo(kneeX + 4.5f, kneeY + 1.2f)
        workPath.lineTo(footX + 4.8f, ankleY)
        workPath.cubicTo(
            footX + 6.4f * dir.coerceAtLeast(0f) + 5.2f, ankleY + 4.0f,
            footX - 6.4f * (-dir).coerceAtLeast(0f) - 5.2f, ankleY + 4.0f,
            footX - 5.2f, ankleY,
        )
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)

        fillPaint.shader = armorGoldShader
        canvas.drawRoundRect(RectF(footX - 4.8f, ankleY - 2.7f, footX + 4.8f, ankleY - 0.3f), 1.2f, 1.2f, fillPaint)
        canvas.drawRoundRect(RectF(footX - 4.8f, ankleY - 2.7f, footX + 4.8f, ankleY - 0.3f), 1.2f, 1.2f, seamPaint)
    }

    private fun drawBackArm(
        canvas: Canvas,
        state: CharacterAvatarState,
        speech: Float,
        move: Float,
        snap: Float,
    ) {
        val p = state.idlePhase
        val sx = 73.5f
        val sy = 53.0f

        val (hx, hy) = when {
            state.mood == CharacterMood.CELEBRATING ->
                (85.0f + cos(p * 5f) * 2.0f) to (33.5f + sin(p * 5f) * 2.2f)
            state.mood == CharacterMood.THINKING ->
                72.0f to (68.0f + sin(p * 2f) * 1.0f)
            state.mood == CharacterMood.DRAGGING ->
                25.5f to (54.0f + sin(p * 3f) * 1.4f)
            else -> {
                val idleHx = 86.5f + cos(p * 1.5f) * 2.2f + speech * cos(p * 4.0f) * 2.4f
                val idleHy = 71.0f + sin(p * 1.9f) * 3.0f - speech * (5.2f + sin(p * 4.4f) * 2.2f)
                lerp(idleHx, 90.5f, maxOf(move, snap * 0.7f)) to
                    (lerp(idleHy, 64.5f, maxOf(move, snap * 0.7f)) - snap * 2.5f)
            }
        }

        val bend = if (state.mood == CharacterMood.DRAGGING) -1f else 1f
        solveElbow(sx, sy, hx, hy, len1 = 10.5f, len2 = 10.5f, bendSign = bend, out = elbowTmp)

        fillPaint.shader = bodyRedShader
        canvas.drawOval(RectF(69.0f, 47.0f, 80.5f, 56.5f), fillPaint)
        canvas.drawOval(RectF(69.0f, 47.0f, 80.5f, 56.5f), outlinePaint)

        fillPaint.shader = silverJointShader
        canvas.drawCircle(72.5f, 54.5f, 2.7f, fillPaint)
        canvas.drawCircle(72.5f, 54.5f, 2.7f, seamPaint)

        drawArmSegment(canvas, sx, sy, elbowTmp.x, elbowTmp.y, rStart = 2.9f, rEnd = 2.7f, shader = armorGoldShader)
        fillPaint.shader = silverJointShader
        canvas.drawCircle(elbowTmp.x, elbowTmp.y, 2.4f, fillPaint)
        drawArmSegment(canvas, elbowTmp.x, elbowTmp.y, hx, hy, rStart = 3.2f, rEnd = 3.2f, shader = bodyRedShader)

        fillPaint.shader = bodyRedShader
        canvas.drawCircle(hx, hy, 4.1f, fillPaint)
        canvas.drawCircle(hx, hy, 4.1f, outlinePaint)
    }

    private fun drawFrontRepulsorArm(
        canvas: Canvas,
        state: CharacterAvatarState,
        speech: Float,
        move: Float,
        snap: Float,
    ) {
        val p = state.idlePhase
        val sx = 38.5f
        val sy = 53.0f
        val aim = maxOf(move, snap).coerceIn(0f, 1f)

        val (hx, hy) = when {
            aim > 0.2f -> lerp(27.0f, 18.0f, aim) to lerp(69.5f, 44.5f, aim)
            state.mood == CharacterMood.THINKING ->
                (44.5f + cos(p * 3f) * 1.0f) to (46.0f + sin(p * 3.2f) * 1.2f)
            state.mood == CharacterMood.CELEBRATING ->
                (26.5f + cos(p * 5f) * 2.2f) to (33.5f + sin(p * 5f) * 2.2f)
            state.mood == CharacterMood.DRAGGING ->
                19.0f to (46.0f + sin(p * 3f) * 1.4f)
            else ->
                (27.0f + cos(p * 1.4f + 0.8f) * 2.2f - speech * 2.4f) to
                    (69.5f + sin(p * 1.9f + 1.0f) * 3.0f - speech * (5.5f + cos(p * 4.2f) * 2.4f))
        }

        solveElbow(sx, sy, hx, hy, len1 = 10.5f, len2 = 11.0f, bendSign = -1f, out = elbowTmp)

        fillPaint.shader = bodyRedShader
        canvas.drawOval(RectF(31.5f, 47.0f, 43.0f, 56.5f), fillPaint)
        canvas.drawOval(RectF(31.5f, 47.0f, 43.0f, 56.5f), outlinePaint)

        fillPaint.shader = silverJointShader
        canvas.drawCircle(39.5f, 54.5f, 2.7f, fillPaint)
        canvas.drawCircle(39.5f, 54.5f, 2.7f, seamPaint)

        drawArmSegment(canvas, sx, sy, elbowTmp.x, elbowTmp.y, rStart = 2.9f, rEnd = 2.7f, shader = armorGoldShader)
        fillPaint.shader = silverJointShader
        canvas.drawCircle(elbowTmp.x, elbowTmp.y, 2.4f, fillPaint)
        drawArmSegment(canvas, elbowTmp.x, elbowTmp.y, hx, hy, rStart = 3.2f, rEnd = 3.2f, shader = bodyRedShader)

        fillPaint.shader = bodyRedShader
        canvas.drawCircle(hx, hy, 4.1f, fillPaint)
        canvas.drawCircle(hx, hy, 4.1f, outlinePaint)

        val repulsorGlow = (0.35f + aim * 0.65f + snap * 0.5f + if (state.mood == CharacterMood.DRAGGING) 0.4f else 0f).coerceIn(0.3f, 1.3f)
        val emitterX = if (aim > 0.25f) 14.8f else hx - 1.5f
        val emitterY = hy
        glowPaint.color = withAlpha(energyGlow, (145 * repulsorGlow).toInt().coerceIn(50, 235))
        canvas.drawCircle(emitterX, emitterY, 3.1f, glowPaint)
        glowPaint.color = withAlpha(energyCore, 245)
        canvas.drawCircle(emitterX, emitterY, 1.55f, glowPaint)
    }

    private fun drawArmSegment(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        rStart: Float,
        rEnd: Float,
        shader: Shader,
    ) {
        val dx = x2 - x1
        val dy = y2 - y1
        val d = hypot(dx, dy).coerceAtLeast(1f)
        val nx = -dy / d
        val ny = dx / d

        fillPaint.shader = shader
        workPath.reset()
        workPath.moveTo(x1 + nx * rStart, y1 + ny * rStart)
        workPath.lineTo(x2 + nx * rEnd, y2 + ny * rEnd)
        workPath.lineTo(x2 - nx * rEnd, y2 - ny * rEnd)
        workPath.lineTo(x1 - nx * rStart, y1 - ny * rStart)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)
    }

    private fun drawChibiTorso(canvas: Canvas, state: CharacterAvatarState, reactorPulse: Float) {
        fillPaint.shader = bodyRedShader
        workPath.reset()
        workPath.moveTo(41.5f, 48.0f)
        workPath.lineTo(70.5f, 48.0f)
        workPath.cubicTo(73.5f, 53.0f, 70.5f, 65.5f, 65.8f, 73.0f)
        workPath.quadTo(56f, 76.0f, 46.2f, 73.0f)
        workPath.cubicTo(41.5f, 65.5f, 38.5f, 53.0f, 41.5f, 48.0f)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)

        fillPaint.shader = armorGoldShader
        workPath.reset()
        workPath.moveTo(44.2f, 63.0f)
        workPath.lineTo(49.5f, 65.0f)
        workPath.lineTo(49.2f, 71.5f)
        workPath.lineTo(45.5f, 70.2f)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, seamPaint)

        workPath.reset()
        workPath.moveTo(67.8f, 63.0f)
        workPath.lineTo(62.5f, 65.0f)
        workPath.lineTo(62.8f, 71.5f)
        workPath.lineTo(66.5f, 70.2f)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, seamPaint)

        canvas.drawLine(50.2f, 64.0f, 61.8f, 64.0f, seamPaint)
        canvas.drawLine(50.0f, 67.5f, 62.0f, 67.5f, seamPaint)
        canvas.drawLine(50.5f, 71.0f, 61.5f, 71.0f, seamPaint)

        glowPaint.color = withAlpha(energyGlow, 175)
        canvas.drawOval(RectF(42.2f, 60.0f, 46.8f, 62.6f), glowPaint)
        canvas.drawOval(RectF(65.2f, 60.0f, 69.8f, 62.6f), glowPaint)
        glowPaint.color = withAlpha(energyCore, 235)
        canvas.drawCircle(44.5f, 61.3f, 1.0f, glowPaint)
        canvas.drawCircle(67.5f, 61.3f, 1.0f, glowPaint)

        val rx = 56f
        val ry = 56.2f
        glowPaint.color = withAlpha(energyGlow, (115 * reactorPulse).toInt().coerceIn(45, 200))
        canvas.drawCircle(rx, ry, 7.3f, glowPaint)

        fillPaint.shader = silverJointShader
        canvas.drawCircle(rx, ry, 5.0f, fillPaint)
        canvas.drawCircle(rx, ry, 5.0f, seamPaint)

        glowPaint.color = withAlpha(energyGlow, 240)
        canvas.drawCircle(rx, ry, 3.6f, glowPaint)
        glowPaint.color = withAlpha(energyCore, 255)
        canvas.drawCircle(rx, ry, 2.3f + state.speechLevel * 0.65f, glowPaint)
    }

    private fun drawOversizedHelmet(
        canvas: Canvas,
        state: CharacterAvatarState,
        speech: Float,
        snap: Float,
    ) {
        fillPaint.shader = bodyRedShader
        canvas.drawOval(RectF(28.5f, 26.5f, 34.5f, 36.5f), fillPaint)
        canvas.drawOval(RectF(28.5f, 26.5f, 34.5f, 36.5f), outlinePaint)
        canvas.drawOval(RectF(77.5f, 26.5f, 83.5f, 36.5f), fillPaint)
        canvas.drawOval(RectF(77.5f, 26.5f, 83.5f, 36.5f), outlinePaint)

        fillPaint.shader = helmetRedShader
        workPath.reset()
        workPath.moveTo(31.5f, 26.0f)
        workPath.cubicTo(31.2f, 9.5f, 43.0f, 5.8f, 56.0f, 5.8f)
        workPath.cubicTo(69.0f, 5.8f, 80.8f, 9.5f, 80.5f, 26.0f)
        workPath.cubicTo(80.2f, 39.5f, 71.5f, 47.8f, 56.0f, 48.2f)
        workPath.cubicTo(40.5f, 47.8f, 31.8f, 39.5f, 31.5f, 26.0f)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)

        canvas.drawArc(RectF(36f, 8f, 76f, 22f), 205f, 130f, false, highlightPaint)

        fillPaint.shader = faceplateGoldShader
        workPath.reset()
        workPath.moveTo(36.2f, 17.5f)
        workPath.lineTo(49.0f, 12.2f)
        workPath.lineTo(51.8f, 19.6f)
        workPath.lineTo(60.2f, 19.6f)
        workPath.lineTo(63.0f, 12.2f)
        workPath.lineTo(75.8f, 17.5f)
        workPath.lineTo(77.0f, 29.0f)
        workPath.lineTo(72.5f, 38.8f)
        workPath.lineTo(66.0f, 44.8f)
        workPath.lineTo(46.0f, 44.8f)
        workPath.lineTo(39.5f, 38.8f)
        workPath.lineTo(35.0f, 29.0f)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)

        canvas.drawLine(36.2f, 30.2f, 42.8f, 35.8f, seamPaint)
        canvas.drawLine(75.8f, 30.2f, 69.2f, 35.8f, seamPaint)

        // Vowel-modulated vocoder jaw opening (0 = narrow O, 0.5 = open A, 1 = wide E/I)
        val openLevel = maxOf(speech, state.moveAmount * 0.4f, state.tapAmount * 0.65f).coerceIn(0f, 1f)
        val vowel = state.speechShape.coerceIn(0f, 1f)
        val jawDrop = openLevel * lerp(3.2f, 1.8f, vowel)
        val jawHalfW = lerp(4.2f, 8.2f, vowel)
        if (openLevel > 0.08f) {
            glowPaint.color = withAlpha(energyGlow, (145 + openLevel * 105).toInt().coerceIn(0, 255))
            canvas.drawRoundRect(RectF(56f - jawHalfW, 41.2f, 56f + jawHalfW, 43.0f + jawDrop), 1.2f, 1.2f, glowPaint)
            strokeGlowPaint.color = energyCore
            strokeGlowPaint.strokeWidth = 1.2f
            canvas.drawLine(56f - jawHalfW * 0.8f, 42.1f + jawDrop * 0.45f, 56f + jawHalfW * 0.8f, 42.1f + jawDrop * 0.45f, strokeGlowPaint)
        } else if (state.listening) {
            glowPaint.color = withAlpha(energyGlow, 180)
            canvas.drawCircle(56f, 42.4f, 1.25f, glowPaint)
        } else {
            canvas.drawLine(46.5f, 42.2f, 65.5f, 42.2f, seamPaint)
        }

        fillPaint.shader = bodyRedShader
        workPath.reset()
        workPath.moveTo(47.2f, 43.2f + jawDrop)
        workPath.lineTo(64.8f, 43.2f + jawDrop)
        workPath.lineTo(61.5f, 48.0f + jawDrop)
        workPath.lineTo(50.5f, 48.0f + jawDrop)
        workPath.close()
        canvas.drawPath(workPath, fillPaint)
        canvas.drawPath(workPath, outlinePaint)

        val moodLookX = if (state.mood == CharacterMood.THINKING) sin(state.idlePhase * 3.5f) * 1.0f else state.lookX
        val eyeY = 30.8f + state.lookY * 0.55f
        val gazeX = moodLookX * 0.8f
        val openness = (1f - state.blinkAmount).coerceIn(0f, 1f)

        if (openness < 0.25f) {
            canvas.drawLine(39.2f + gazeX, eyeY, 49.5f + gazeX, eyeY + 0.8f, outlinePaint)
            canvas.drawLine(62.5f + gazeX, eyeY + 0.8f, 72.8f + gazeX, eyeY, outlinePaint)
        } else {
            val h = 2.45f * openness
            val bright = (205 + (speech * 50 + snap * 50).toInt()).coerceIn(205, 255)

            glowPaint.color = withAlpha(energyGlow, (130 * openness).toInt())
            canvas.drawOval(RectF(37.5f + gazeX, eyeY - h - 1.3f, 51.2f + gazeX, eyeY + h + 1.3f), glowPaint)
            canvas.drawOval(RectF(60.8f + gazeX, eyeY - h - 1.3f, 74.5f + gazeX, eyeY + h + 1.3f), glowPaint)

            glowPaint.color = withAlpha(energyCore, bright)
            workPath.reset()
            workPath.moveTo(39.0f + gazeX, eyeY - h * 0.85f)
            workPath.lineTo(49.8f + gazeX, eyeY - h * 0.15f)
            workPath.lineTo(49.0f + gazeX, eyeY + h * 0.95f)
            workPath.lineTo(40.2f + gazeX, eyeY + h * 0.75f)
            workPath.close()
            canvas.drawPath(workPath, glowPaint)

            workPath.reset()
            workPath.moveTo(73.0f + gazeX, eyeY - h * 0.85f)
            workPath.lineTo(62.2f + gazeX, eyeY - h * 0.15f)
            workPath.lineTo(63.0f + gazeX, eyeY + h * 0.95f)
            workPath.lineTo(71.8f + gazeX, eyeY + h * 0.75f)
            workPath.close()
            canvas.drawPath(workPath, glowPaint)

            if (state.mood == CharacterMood.THINKING) {
                // Tactical visor HUD scan beam sweeping below eyes
                val scanX = 56f + sin(state.idlePhase * 3.5f) * 14f
                glowPaint.color = withAlpha(energyGlow, 60)
                workPath.reset()
                workPath.moveTo(45f + gazeX, eyeY + 1.0f)
                workPath.lineTo(scanX - 7f, 44f)
                workPath.lineTo(scanX + 7f, 44f)
                workPath.lineTo(67f + gazeX, eyeY + 1.0f)
                workPath.close()
                canvas.drawPath(workPath, glowPaint)
            }
        }
    }

    private fun drawCelebrationFlares(canvas: Canvas, phase: Float) {
        for (i in 0 until 6) {
            val angle = phase * 2.5f + i * (PI.toFloat() / 3f)
            val sx = 56f + cos(angle) * 34f
            val sy = 34f + sin(angle) * 26f
            glowPaint.color = withAlpha(if (i % 2 == 0) energyCore else 0xFFFFD54F.toInt(), 215)
            drawFourPointStar(canvas, sx, sy, 2.8f)
        }
    }

    private fun drawRepulsorBlast(canvas: Canvas, cx: Float, cy: Float, snap: Float) {
        val alpha = (snap * 250f).toInt().coerceIn(0, 255)
        val r = 5.4f + (1f - snap) * 9.0f

        strokeGlowPaint.color = withAlpha(energyGlow, alpha)
        strokeGlowPaint.strokeWidth = 2.0f
        canvas.drawCircle(cx, cy, r * 1.15f, strokeGlowPaint)

        strokeGlowPaint.color = withAlpha(energyCore, (alpha * 0.7f).toInt())
        strokeGlowPaint.strokeWidth = 1.1f
        canvas.drawCircle(cx, cy, r * 1.58f, strokeGlowPaint)

        for (i in 0 until 6) {
            val angle = (-PI * 0.88) + i * (PI * 0.30)
            canvas.drawLine(
                cx + (cos(angle) * r * 0.55f).toFloat(),
                cy + (sin(angle) * r * 0.55f).toFloat(),
                cx + (cos(angle) * r * 1.6f).toFloat(),
                cy + (sin(angle) * r * 1.6f).toFloat(),
                strokeGlowPaint,
            )
        }

        glowPaint.color = withAlpha(energyCore, alpha)
        drawFourPointStar(canvas, cx, cy, r)
    }

    private fun drawFourPointStar(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val inner = r * 0.28f
        starPath.reset()
        starPath.moveTo(cx, cy - r)
        starPath.lineTo(cx + inner, cy - inner)
        starPath.lineTo(cx + r, cy)
        starPath.lineTo(cx + inner, cy + inner)
        starPath.lineTo(cx, cy + r)
        starPath.lineTo(cx - inner, cy + inner)
        starPath.lineTo(cx - r, cy)
        starPath.lineTo(cx - inner, cy - inner)
        starPath.close()
        canvas.drawPath(starPath, glowPaint)
    }
}
