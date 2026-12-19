package com.example.mycompose.mouse.accessibility

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
import android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.mycompose.mouse.R
import com.example.mycompose.mouse.live.GeminiLiveProtocol
import kotlin.math.roundToInt

/**
 * Non-touchable TYPE_ACCESSIBILITY_OVERLAY layer matching Joyride's visual design:
 * - Animated cursor pointer with smooth glide & tap pulse ring
 * - Temporary ink/highlight annotations (circle, box, label)
 * - Floating live caption bubble & voice activity status dot
 * - Optional end-of-session pill banner
 */
class OverlayManager(private val service: AccessibilityService) : AutoCloseable {

    private val wm = service.getSystemService(WindowManager::class.java)!!
    private val main = Handler(Looper.getMainLooper())
    private val d = service.resources.displayMetrics.density

    private fun dp(v: Int): Int = (v * d).roundToInt()

    private fun currentTopInset(): Int = wm.maximumWindowMetrics.windowInsets
        .getInsetsIgnoringVisibility(
            android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout(),
        ).top

    private val inkLayer = InkOverlayView(service)
    private val pointerLayer = PointerOverlayView(service)
    private val captionLayer = CaptionOverlayView(service)

    private val rootLayer = object : FrameLayout(service) {
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val lp = captionLayer.layoutParams as? LayoutParams ?: return
            val inset = currentTopInset()
            val maxCaptionW = minOf(w - dp(32), dp(460)).coerceAtLeast(dp(180))
            captionLayer.setMaxLabelWidth(maxCaptionW)
            lp.setMargins(dp(16), inset + dp(8), dp(16), dp(48))
            captionLayer.layoutParams = lp
        }
    }.apply {
        clipChildren = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(inkLayer, MATCH_PARENT, MATCH_PARENT)
        addView(pointerLayer, MATCH_PARENT, MATCH_PARENT)
        addView(
            captionLayer,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { setMargins(dp(16), currentTopInset() + dp(8), dp(16), dp(48)) },
        )
    }

    private var endPillView: View? = null

    init {
        main.post {
            if (rootLayer.parent == null) {
                wm.addView(
                    rootLayer,
                    overlayParams(MATCH_PARENT, MATCH_PARENT, FLAG_NOT_TOUCHABLE or FLAG_KEEP_SCREEN_ON),
                )
            }
            pointerLayer.showConnecting()
            captionLayer.setStatus("Connecting…", active = false)
        }
    }

    private fun overlayParams(w: Int, h: Int, extraFlags: Int) = WindowManager.LayoutParams(
        w,
        h,
        TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or extraFlags,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    fun onConnected() {
        main.post {
            pointerLayer.showReady()
            captionLayer.setStatus("Listening", active = true)
        }
    }

    fun onUserTouchInterrupted() {
        main.post {
            inkLayer.clear()
            captionLayer.setStatus("Your touch — waiting", active = false)
        }
    }

    fun onTargetChanged(available: Boolean) {
        main.post {
            inkLayer.clear()
            pointerLayer.targetChanged(available)
        }
    }

    fun onVoiceActivity(speaking: Boolean) {
        main.post {
            captionLayer.setVoiceActive(speaking)
        }
    }

    fun onVoiceLevel(level: Float) {
        main.post {
            captionLayer.setVoiceLevel(level)
        }
    }

    fun onAiSpeaking(speaking: Boolean) {
        main.post {
            captionLayer.setAiSpeaking(speaking)
        }
    }

    fun showCaption(text: String) {
        main.post {
            captionLayer.showCaption(text)
        }
    }

    fun clearCaption() {
        main.post {
            captionLayer.clearCaption()
        }
    }

    fun movePointerAndPulse(x: Float, y: Float, press: Boolean, durationMs: Long = 110L) {
        main.post {
            pointerLayer.point(x, y, press, durationMs)
        }
    }

    fun drawAnnotation(action: GeminiLiveProtocol.ValidatedAction.DrawAnnotation) {
        main.post {
            inkLayer.addAnnotation(action)
        }
    }

    fun clearAnnotations() {
        main.post {
            inkLayer.clear()
        }
    }

    fun showEndPill(message: String) {
        main.post {
            val keyguard = service.getSystemService(KeyguardManager::class.java)
            val power = service.getSystemService(PowerManager::class.java)
            if (keyguard?.isKeyguardLocked == true || power?.isInteractive == false) return@post
            dismissEndPillInternal()
            val icon = service.getDrawable(R.drawable.cursor_pointer)?.apply {
                setBounds(0, 0, dp(18), dp(18))
            }
            val pill = TextView(service).apply {
                background = GradientDrawable().apply {
                    setColor(0xFF101014.toInt())
                    cornerRadius = dp(32).toFloat()
                    setStroke(maxOf(1, dp(1)), 0x55FFFFFF)
                }
                text = message
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(Color.WHITE)
                includeFontPadding = false
                gravity = Gravity.CENTER
                setCompoundDrawables(icon, null, null, null)
                compoundDrawablePadding = dp(7)
                setPadding(dp(17), dp(8), dp(17), dp(8))
                minimumHeight = dp(36)
            }
            endPillView = pill
            runCatching {
                wm.addView(
                    pill,
                    overlayParams(WRAP_CONTENT, WRAP_CONTENT, FLAG_NOT_TOUCHABLE).apply {
                        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        y = currentTopInset() + dp(8)
                    },
                )
                pill.postDelayed({ if (endPillView === pill) dismissEndPillInternal() }, 4_500L)
            }
        }
    }

    private fun dismissEndPillInternal() {
        val pill = endPillView ?: return
        endPillView = null
        if (pill.parent != null) {
            runCatching { wm.removeViewImmediate(pill) }
        }
    }

    override fun close() {
        main.post {
            inkLayer.clear()
            pointerLayer.stopIdle()
            if (rootLayer.parent != null) {
                runCatching { wm.removeViewImmediate(rootLayer) }
            }
        }
    }

    /** Joyride-inspired cursor pointer with glide interpolation, gentle idle sway, and click ring. */
    private class PointerOverlayView(context: Context) : FrameLayout(context) {
        private val d = resources.displayMetrics.density
        private val glide = PathInterpolator(0.2f, 0f, 0.15f, 1f)
        private var destination: PointF? = null
        private var available = false
        private var connecting = true

        private val cursor = ImageView(context).apply {
            setImageResource(R.drawable.cursor_pointer)
            alpha = 0f
        }

        private val pulse = object : View(context) {
            private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            override fun onDraw(canvas: Canvas) {
                pen.color = 0xFF161522.toInt()
                pen.strokeWidth = 5 * d
                canvas.drawCircle(width / 2f, height / 2f, 26 * d, pen)
                pen.color = Color.WHITE
                pen.strokeWidth = 3 * d
                canvas.drawCircle(width / 2f, height / 2f, 26 * d, pen)
            }
        }.apply { alpha = 0f }

        private val idleSway = ValueAnimator.ofFloat(-4f, 4f).apply {
            duration = 2200L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { cursor.rotation = it.animatedValue as Float }
        }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            clipChildren = false
            layoutDirection = LAYOUT_DIRECTION_LTR
            addView(pulse, (62 * d).toInt(), (62 * d).toInt())
            addView(cursor, (44 * d).toInt(), (44 * d).toInt())
            cursor.pivotX = 4 * d
            cursor.pivotY = 4 * d
        }

        fun showConnecting() {
            connecting = true
            ensureParked()
        }

        fun showReady() {
            connecting = false
            ensureParked()
        }

        fun targetChanged(isAvailable: Boolean) {
            available = isAvailable
            pulse.animate().cancel()
            pulse.alpha = 0f
            if (available || connecting) {
                ensureParked()
            } else {
                cursor.animate().cancel()
                cursor.alpha = 0f
                stopIdle()
            }
        }

        fun stopIdle() {
            idleSway.cancel()
            cursor.rotation = 0f
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (oldw > 0 && oldh > 0) {
                destination = null
                cursor.alpha = 0f
            }
            ensureParked()
        }

        private fun ensureParked() {
            if ((!available && !connecting) || width == 0 || height == 0) return
            if (cursor.alpha == 0f) {
                val startX = destination?.x ?: (width * 0.38f)
                val startY = destination?.y ?: (height * 0.33f)
                point(startX, startY, press = false, travelMs = 0L)
            }
            if (!idleSway.isStarted && ValueAnimator.areAnimatorsEnabled()) {
                idleSway.start()
            }
        }

        fun point(x: Float, y: Float, press: Boolean, travelMs: Long) {
            if (width == 0 || height == 0) return
            destination = PointF(x, y)
            val left = x - cursor.pivotX
            val top = y - cursor.pivotY
            val sx = if (x + 41 * d > width) -1f else 1f
            val sy = if (y + 41 * d > height) -1f else 1f

            cursor.animate().cancel()
            cursor.scaleX = sx
            cursor.scaleY = sy
            if (cursor.alpha == 0f || travelMs <= 0L) {
                cursor.translationX = left
                cursor.translationY = top
                cursor.alpha = 1f
            } else {
                cursor.animate()
                    .translationX(left)
                    .translationY(top)
                    .setDuration(travelMs)
                    .setInterpolator(glide)
                    .start()
            }

            if (press) {
                pulse.animate().cancel()
                pulse.translationX = x - 31 * d
                pulse.translationY = y - 31 * d
                pulse.alpha = 1f
                pulse.scaleX = 0.25f
                pulse.scaleY = 0.25f
                pulse.animate().scaleX(1f).scaleY(1f).alpha(0f).setDuration(320L).start()

                cursor.scaleX = sx * 0.82f
                cursor.scaleY = sy * 0.74f
                cursor.animate()
                    .scaleX(sx)
                    .scaleY(sy)
                    .setDuration(190L)
                    .setInterpolator(OvershootInterpolator(2f))
                    .start()
            }
        }
    }

    /** Temporary highlight annotations (circle, box, label) drawn above the active app. */
    private class InkOverlayView(context: Context) : View(context) {
        private val d = resources.displayMetrics.density
        private val marks = mutableListOf<GeminiLiveProtocol.ValidatedAction.DrawAnnotation>()
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4 * d
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6.5f * d
            color = 0xAAFFFFFF.toInt()
        }
        private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xEA111116.toInt()
        }
        private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 14f * d
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        private val clearTask = Runnable { clear() }

        fun addAnnotation(action: GeminiLiveProtocol.ValidatedAction.DrawAnnotation) {
            removeCallbacks(clearTask)
            marks.add(action)
            if (marks.size > 12) marks.removeAt(0)
            invalidate()
            postDelayed(clearTask, 8_000L)
        }

        fun clear() {
            removeCallbacks(clearTask)
            if (marks.isEmpty()) return
            marks.clear()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0 || marks.isEmpty()) return
            for (item in marks) {
                val color = when (item.color) {
                    "red" -> 0xFFFF4451.toInt()
                    "green" -> 0xFF14BD79.toInt()
                    "white" -> Color.WHITE
                    else -> 0xFF459DFF.toInt()
                }
                strokePaint.color = color
                val cx = item.x.toFloat() / GeminiLiveProtocol.NORMALIZED_MAX * width
                val cy = item.y.toFloat() / GeminiLiveProtocol.NORMALIZED_MAX * height
                when (item.kind) {
                    "circle" -> {
                        val r = (item.radiusOrEndX.toFloat() / GeminiLiveProtocol.NORMALIZED_MAX * minOf(width, height))
                            .coerceIn(18f * d, minOf(width, height) * 0.45f)
                        canvas.drawCircle(cx, cy, r, rimPaint)
                        canvas.drawCircle(cx, cy, r, strokePaint)
                    }
                    "box" -> {
                        val ex = item.radiusOrEndX.toFloat() / GeminiLiveProtocol.NORMALIZED_MAX * width
                        val ey = item.endY.toFloat() / GeminiLiveProtocol.NORMALIZED_MAX * height
                        val rect = RectF(minOf(cx, ex), minOf(cy, ey), maxOf(cx, ex), maxOf(cy, ey))
                        canvas.drawRoundRect(rect, 12f * d, 12f * d, rimPaint)
                        canvas.drawRoundRect(rect, 12f * d, 12f * d, strokePaint)
                    }
                    else -> {
                        val dotPath = Path().apply { addCircle(cx, cy, 8f * d, Path.Direction.CW) }
                        canvas.drawPath(dotPath, rimPaint)
                        canvas.drawPath(dotPath, strokePaint)
                    }
                }
                if (item.label.isNotBlank()) {
                    val padH = 10f * d
                    val padV = 6f * d
                    val textW = labelTextPaint.measureText(item.label)
                    val fm = labelTextPaint.fontMetrics
                    val textH = fm.descent - fm.ascent
                    val boxW = textW + padH * 2
                    val boxH = textH + padV * 2
                    val left = (cx - boxW / 2f).coerceIn(8f * d, (width - boxW - 8f * d).coerceAtLeast(8f * d))
                    val top = (cy - boxH - 14f * d).coerceIn(48f * d, (height - boxH - 8f * d).coerceAtLeast(48f * d))
                    val bgRect = RectF(left, top, left + boxW, top + boxH)
                    canvas.drawRoundRect(bgRect, boxH / 2f, boxH / 2f, labelBgPaint)
                    canvas.drawText(item.label, left + padH, top + padV - fm.ascent, labelTextPaint)
                }
            }
        }
    }

    /** Floating frosted pill with animated equalizer bars, listening status, and live captions. */
    private class CaptionOverlayView(context: Context) : LinearLayout(context) {
        private val d = resources.displayMetrics.density
        private fun dp(v: Int) = (v * d).roundToInt()

        private val waveform = VoiceWaveformView(context)

        private val label = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        private val fadeCaptionTask = Runnable {
            label.text = statusText
        }

        private var statusText = "Connecting…"

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            elevation = 8 * d
            setPadding(dp(14), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply {
                setColor(0xF2121218.toInt())
                cornerRadius = dp(26).toFloat()
                setStroke(maxOf(1, dp(1)), 0x38FFFFFF)
            }
            addView(waveform, LayoutParams(dp(24), dp(18)).apply { marginEnd = dp(10) })
            addView(label, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }

        fun setStatus(text: String, active: Boolean) {
            statusText = text
            label.text = text
            waveform.setListeningState(active)
        }

        fun setMaxLabelWidth(maxPillWidthPx: Int) {
            label.maxWidth = (maxPillWidthPx - dp(68)).coerceAtLeast(dp(120))
        }

        fun setVoiceActive(speaking: Boolean) {
            waveform.setUserSpeaking(speaking)
        }

        fun setVoiceLevel(level: Float) {
            waveform.pushLevel(level)
        }

        fun setAiSpeaking(speaking: Boolean) {
            waveform.setAiSpeaking(speaking)
        }

        fun showCaption(text: String) {
            removeCallbacks(fadeCaptionTask)
            label.text = text.trim()
            postDelayed(fadeCaptionTask, 6_000L)
        }

        fun clearCaption() {
            removeCallbacks(fadeCaptionTask)
            label.text = statusText
        }
    }

    /** 5-bar animated waveform indicator that breathes softly while listening and reacts to speech. */
    private class VoiceWaveformView(context: Context) : View(context) {
        private val d = resources.displayMetrics.density
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFF459DFF.toInt()
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0x44459DFF
        }

        private var phase = 0f
        private var smoothedLevel = 0.08f
        private var targetLevel = 0.08f
        private var listening = false
        private var userSpeaking = false
        private var aiSpeaking = false

        private val phaseAnimator = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
            duration = 1400L
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                val baseFloor = if (listening) 0.16f else 0.06f
                val effectiveTarget = maxOf(baseFloor, if (aiSpeaking) 0.62f else targetLevel)
                smoothedLevel += (effectiveTarget - smoothedLevel) * 0.28f
                targetLevel *= 0.88f
                invalidate()
            }
        }

        fun setListeningState(active: Boolean) {
            listening = active
            if (active && !phaseAnimator.isStarted && ValueAnimator.areAnimatorsEnabled()) {
                phaseAnimator.start()
            }
            updateTint()
            invalidate()
        }

        fun setUserSpeaking(speaking: Boolean) {
            userSpeaking = speaking
            updateTint()
        }

        fun setAiSpeaking(speaking: Boolean) {
            aiSpeaking = speaking
            updateTint()
        }

        fun pushLevel(level: Float) {
            if (level > targetLevel) targetLevel = level.coerceIn(0f, 1f)
        }

        private fun updateTint() {
            val activeColor = when {
                aiSpeaking -> 0xFF67B3FF.toInt()
                userSpeaking -> 0xFF14BD79.toInt()
                listening -> 0xFF2ED493.toInt()
                else -> 0xFF459DFF.toInt()
            }
            barPaint.color = activeColor
            glowPaint.color = (activeColor and 0x00FFFFFF) or 0x3D000000
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (!phaseAnimator.isStarted && ValueAnimator.areAnimatorsEnabled()) {
                phaseAnimator.start()
            }
        }

        override fun onDetachedFromWindow() {
            phaseAnimator.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            val barCount = 5
            val barWidth = 2.6f * d
            val gap = (width - barCount * barWidth) / (barCount - 1).coerceAtLeast(1)
            val centerY = height / 2f
            val maxHalfH = height * 0.44f
            val minHalfH = 2.2f * d

            for (i in 0 until barCount) {
                val centerBias = 1f - kotlin.math.abs(i - 2) * 0.18f
                val wave = 0.5f + 0.5f * kotlin.math.sin((phase + i * 0.9f).toDouble()).toFloat()
                val amp = (smoothedLevel * 0.78f + wave * (0.22f + smoothedLevel * 0.55f)) * centerBias
                val halfH = (minHalfH + (maxHalfH - minHalfH) * amp).coerceIn(minHalfH, maxHalfH)
                val left = i * (barWidth + gap)
                val right = left + barWidth
                val radius = barWidth / 2f

                canvas.drawRoundRect(
                    left - 0.8f * d,
                    centerY - halfH - 0.8f * d,
                    right + 0.8f * d,
                    centerY + halfH + 0.8f * d,
                    radius + d,
                    radius + d,
                    glowPaint,
                )
                canvas.drawRoundRect(left, centerY - halfH, right, centerY + halfH, radius, radius, barPaint)
            }
        }
    }
}
