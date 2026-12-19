package com.example.mycompose.mouse.accessibility

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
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
import com.example.mycompose.mouse.auth.ApiKeyStore
import com.example.mycompose.mouse.live.GeminiLiveProtocol
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Non-touchable TYPE_ACCESSIBILITY_OVERLAY layer matching Joyride's visual design:
 * - Animated customizable cursor pointer with comet trail, spring bounce, velocity tilt & tap pulse
 * - Temporary ink/highlight annotations (circle, box, label)
 * - Floating live caption bubble & voice activity waveform pill
 * - Optional end-of-session pill banner
 */
class OverlayManager(
    private val service: AccessibilityService,
    private val cursorConfig: ApiKeyStore.CursorConfig = ApiKeyStore.CursorConfig(),
) : AutoCloseable {

    private val wm = service.getSystemService(WindowManager::class.java)!!
    private val main = Handler(Looper.getMainLooper())
    private val d = service.resources.displayMetrics.density

    private fun dp(v: Int): Int = (v * d).roundToInt()

    private fun currentTopInset(): Int = wm.maximumWindowMetrics.windowInsets
        .getInsetsIgnoringVisibility(
            android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout(),
        ).top

    private val inkLayer = InkOverlayView(service)
    private val pointerLayer = PointerOverlayView(service, cursorConfig)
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

    fun onPhaseStatus(text: String, active: Boolean = true) {
        main.post {
            captionLayer.setStatus(text, active)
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

    fun movePointerAndPulse(x: Float, y: Float, press: Boolean, durationMs: Long = 140L) {
        main.post {
            pointerLayer.point(x, y, press, durationMs, onArrived = null)
        }
    }

    /**
     * Smoothly animates the cursor (emitting Genie sparkles/trail) to (x, y) and invokes [onArrived]
     * at the exact moment it reaches the target so taps never land before the cursor arrives.
     */
    fun movePointerAndArrive(
        x: Float,
        y: Float,
        pressOnArrive: Boolean = true,
        durationMs: Long = 160L,
        onArrived: () -> Unit,
    ) {
        main.post {
            pointerLayer.point(x, y, pressOnArrive, durationMs, onArrived = onArrived)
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

    /** Customizable animated cursor pointer with Genie sparkles, blinking eyes & arrive-first sync. */
    private class PointerOverlayView(
        context: Context,
        private val config: ApiKeyStore.CursorConfig,
    ) : FrameLayout(context) {
        private val d = resources.displayMetrics.density
        private val cursorDp = config.size.dp
        private val cursorPx = (cursorDp * d).toInt()
        private val glide = PathInterpolator(0.22f, 0.0f, 0.14f, 1.0f)
        private val spring = OvershootInterpolator(1.3f)
        private var destination: PointF? = null
        private var currentPos: PointF? = null
        private var available = false
        private var connecting = true
        private var playedStartupSweep = false
        private var moveAnimator: ValueAnimator? = null
        private var scaleAnimator: ValueAnimator? = null
        private var pendingArrival: (() -> Unit)? = null
        private var flipX = 1f
        private var flipY = 1f
        private var livingScale = if (config.dynamicSize) REST_SCALE else 1f
        private var breathScale = 1f

        private val sparklesActive =
            config.sparkles || config.animation == ApiKeyStore.CursorAnimation.GENIE_SPARKLES
        private val trailActive =
            sparklesActive || config.animation == ApiKeyStore.CursorAnimation.TRAIL || config.animation == ApiKeyStore.CursorAnimation.SPRING

        private val trailLayer = TrailOverlayView(context, config.color.argb, genieSparkles = sparklesActive)

        private val cursor = CursorGlyphView(context, config.color.argb, glowHalo = sparklesActive).apply {
            alpha = 0f
        }

        private val pulse = object : View(context) {
            private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            override fun onDraw(canvas: Canvas) {
                pen.color = (config.color.argb and 0x00FFFFFF) or 0xAA000000.toInt()
                pen.strokeWidth = 5 * d
                canvas.drawCircle(width / 2f, height / 2f, 26 * d, pen)
                pen.color = Color.WHITE
                pen.strokeWidth = 2.8f * d
                canvas.drawCircle(width / 2f, height / 2f, 26 * d, pen)
            }
        }.apply { alpha = 0f }

        private var idleRiseAtMs = 0L
        private var idleFallAtMs = 0L
        private var idleResumeAtMs = 0L

        private fun idleEase(progress: Float): Float {
            val x = progress.coerceIn(0f, 1f)
            return x * x * (3f - 2f * x)
        }

        private fun notifyIdleMove(durationMs: Long) {
            val now = idleSway.currentPlayTime
            if (now >= idleResumeAtMs) {
                idleRiseAtMs = idleResumeAtMs
                idleFallAtMs = now
            }
            idleResumeAtMs = maxOf(idleResumeAtMs, now + durationMs + 240L)
        }

        private val idleSway = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = 4800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val pos = currentPos ?: return@addUpdateListener
                val dest = destination ?: return@addUpdateListener
                if (config.idleSway && moveAnimator == null &&
                    kotlin.math.abs(pos.x - dest.x) < 2f && kotlin.math.abs(pos.y - dest.y) < 2f
                ) {
                    val now = it.currentPlayTime
                    val strength = if (now >= idleResumeAtMs) {
                        idleEase((now - idleResumeAtMs) / 480f)
                    } else {
                        idleEase((now - idleRiseAtMs) / 480f) * (1f - idleEase((now - idleFallAtMs) / 150f))
                    }
                    val phase = (now % 4800L) * (2.0 * PI / 4800.0)
                    cursor.rotation = (strength * (-3.5 * sin(phase) - 0.75 * sin(2.0 * phase))).toFloat()
                    breathScale = 1f + strength * (sin(phase * 1.5).toFloat() * 0.025f)
                    applyCompositeScale()
                }
            }
        }

        private val blinkAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 175L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val f = it.animatedFraction
                // Organic asymmetric blink: snappy close (0..0.34), soft hold (0.34..0.46), gentle open (0.46..1.0)
                val blink = when {
                    f < 0.34f -> (f / 0.34f).let { p -> p * p }
                    f < 0.46f -> 1f
                    else -> ((1f - f) / 0.54f).let { p -> 1f - (1f - p) * (1f - p) }
                }
                cursor.setBlink(blink)
            }
        }

        private val doubleBlinkTask = Runnable {
            if ((available || connecting) && cursor.alpha > 0.2f && ValueAnimator.areAnimatorsEnabled()) {
                blinkAnimator.cancel()
                blinkAnimator.start()
            }
        }

        private val blinkLoop = object : Runnable {
            override fun run() {
                if ((available || connecting) && cursor.alpha > 0.2f && ValueAnimator.areAnimatorsEnabled()) {
                    blinkAnimator.cancel()
                    blinkAnimator.start()
                    if (Random.nextFloat() < 0.28f) {
                        removeCallbacks(doubleBlinkTask)
                        postDelayed(doubleBlinkTask, 210L)
                    }
                    // Subtle curious idle eye glance
                    if (moveAnimator == null) {
                        cursor.setLookDirection(
                            (Random.nextFloat() - 0.5f) * 1.6f,
                            (Random.nextFloat() - 0.5f) * 1.2f,
                        )
                    }
                }
                postDelayed(this, Random.nextLong(2400L, 4100L))
            }
        }

        private val relaxScaleTask = Runnable {
            if (moveAnimator == null && config.dynamicSize) {
                animateLivingScale(REST_SCALE, 340L)
            }
        }

        private val hoverThrusterLoop = object : Runnable {
            override fun run() {
                if ((available || connecting) && cursor.alpha > 0.35f && sparklesActive) {
                    val pos = currentPos
                    if (pos != null && moveAnimator == null) {
                        val nozzle = computeTailNozzle(pos.x, pos.y)
                        val rad = Math.toRadians(cursor.rotation.toDouble())
                        val exhaustAngle = (if (flipX >= 0f) 0.78 else Math.PI - 0.78) + rad
                        trailLayer.emitHoverPlume(
                            nozzle.x,
                            nozzle.y,
                            cos(exhaustAngle).toFloat(),
                            sin(exhaustAngle).toFloat(),
                        )
                    }
                }
                postDelayed(this, 56L)
            }
        }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            clipChildren = false
            layoutDirection = LAYOUT_DIRECTION_LTR
            addView(trailLayer, MATCH_PARENT, MATCH_PARENT)
            addView(pulse, (62 * d).toInt(), (62 * d).toInt())
            addView(cursor, cursorPx, cursorPx)
            val pivotRatio = 4f / 44f
            cursor.pivotX = cursorPx * pivotRatio
            cursor.pivotY = cursorPx * pivotRatio
        }

        fun showConnecting() {
            connecting = true
            ensureParked()
        }

        fun showReady() {
            connecting = false
            if (!playedStartupSweep && width > 0 && height > 0 && ValueAnimator.areAnimatorsEnabled()) {
                playedStartupSweep = true
                playAliveEntrance()
            } else {
                ensureParked()
            }
        }

        fun targetChanged(isAvailable: Boolean) {
            available = isAvailable
            cancelMove(firePending = false)
            pulse.animate().cancel()
            pulse.alpha = 0f
            trailLayer.clear()
            if (available || connecting) {
                ensureParked()
            } else {
                cursor.animate().cancel()
                cursor.alpha = 0f
                stopIdle()
            }
        }

        fun stopIdle() {
            removeCallbacks(blinkLoop)
            removeCallbacks(doubleBlinkTask)
            removeCallbacks(relaxScaleTask)
            removeCallbacks(hoverThrusterLoop)
            cancelMove(firePending = false)
            scaleAnimator?.cancel()
            idleSway.cancel()
            idleResumeAtMs = 0L
            blinkAnimator.cancel()
            trailLayer.setBoostPlume(0f, 0f, 0f, 0f, 0f)
            cursor.setBlink(0f)
            cursor.rotation = 0f
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (oldw > 0 && oldh > 0) {
                cancelMove(firePending = false)
                destination = null
                currentPos = null
                cursor.alpha = 0f
            }
            if (!connecting && !playedStartupSweep && w > 0 && h > 0 && ValueAnimator.areAnimatorsEnabled()) {
                playedStartupSweep = true
                playAliveEntrance()
            } else {
                ensureParked()
            }
        }

        private fun ensureParked() {
            if ((!available && !connecting) || width == 0 || height == 0) return
            if (cursor.alpha == 0f) {
                val startX = destination?.x ?: (width * 0.42f)
                val startY = destination?.y ?: (height * 0.34f)
                point(startX, startY, press = false, travelMs = 0L, onArrived = null)
            }
            if (config.idleSway && !idleSway.isStarted && ValueAnimator.areAnimatorsEnabled()) {
                idleSway.start()
            }
            removeCallbacks(blinkLoop)
            postDelayed(blinkLoop, 1200L)
            removeCallbacks(hoverThrusterLoop)
            if (sparklesActive && ValueAnimator.areAnimatorsEnabled()) {
                postDelayed(hoverThrusterLoop, 90L)
            }
        }

        private fun computeTailNozzle(tipX: Float, tipY: Float): PointF {
            val scale = livingScale * breathScale
            val localDx = (19.5f / 44f) * cursorPx * flipX * scale
            val localDy = (20.5f / 44f) * cursorPx * flipY * scale
            val rad = Math.toRadians(cursor.rotation.toDouble())
            val cosR = cos(rad).toFloat()
            val sinR = sin(rad).toFloat()
            return PointF(
                tipX + localDx * cosR - localDy * sinR,
                tipY + localDx * sinR + localDy * cosR,
            )
        }

        private fun applyCompositeScale() {
            val s = livingScale * breathScale
            cursor.scaleX = flipX * s
            cursor.scaleY = flipY * s
        }

        private fun animateLivingScale(targetScale: Float, durationMs: Long) {
            scaleAnimator?.cancel()
            val startScale = livingScale
            if (durationMs <= 0L || kotlin.math.abs(startScale - targetScale) < 0.01f) {
                livingScale = targetScale
                applyCompositeScale()
                return
            }
            scaleAnimator = ValueAnimator.ofFloat(startScale, targetScale).apply {
                duration = durationMs
                interpolator = glide
                addUpdateListener {
                    livingScale = it.animatedValue as Float
                    applyCompositeScale()
                }
                start()
            }
        }

        /** Smooth living Genie-rocket sweep across the screen when a session starts. */
        private fun playAliveEntrance() {
            if (width == 0 || height == 0) return
            cancelMove(firePending = false)
            removeCallbacks(hoverThrusterLoop)
            val w = width.toFloat()
            val h = height.toFloat()
            val p0 = PointF(w * 0.16f, h * 0.24f)
            val p1 = PointF(w * 0.78f, h * 0.22f)
            val p2 = PointF(w * 0.26f, h * 0.46f)
            val p3 = PointF(w * 0.46f, h * 0.34f)

            currentPos = PointF(p0.x, p0.y)
            destination = PointF(p3.x, p3.y)
            livingScale = if (config.dynamicSize) FLIGHT_SCALE else 1f
            breathScale = 1f
            placeCursorImmediate(p0.x, p0.y)
            cursor.alpha = 0f
            cursor.animate().alpha(1f).setDuration(120L).start()

            var lastEmitDist = 0f
            var prevX = p0.x
            var prevY = p0.y
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 560L
                interpolator = glide
                addUpdateListener { va ->
                    val t = va.animatedFraction
                    val u = 1f - t
                    val cx = u * u * u * p0.x + 3f * u * u * t * p1.x + 3f * u * t * t * p2.x + t * t * t * p3.x
                    val cy = u * u * u * p0.y + 3f * u * u * t * p1.y + 3f * u * t * t * p2.y + t * t * t * p3.y
                    val dx = cx - prevX
                    val dy = cy - prevY
                    prevX = cx
                    prevY = cy
                    currentPos = PointF(cx, cy)
                    if (config.dynamicSize) {
                        livingScale = if (t > 0.72f) {
                            val landT = (t - 0.72f) / 0.28f
                            FLIGHT_SCALE + (LAND_SCALE - FLIGHT_SCALE) * landT
                        } else {
                            FLIGHT_SCALE
                        }
                        applyCompositeScale()
                    }
                    cursor.translationX = cx - cursor.pivotX
                    cursor.translationY = cy - cursor.pivotY
                    cursor.rotation = (dx / maxOf(1f, w) * 180f).coerceIn(-18f, 18f)
                    cursor.setLookDirection(dx, dy)
                    val boost = sin(t * PI).toFloat().coerceIn(0.25f, 1f)
                    val nozzle = computeTailNozzle(cx, cy)
                    if (trailActive) {
                        trailLayer.setBoostPlume(nozzle.x, nozzle.y, -dx, -dy, boost)
                    }
                    lastEmitDist += hypot(dx, dy)
                    if (trailActive && lastEmitDist >= 8f * d) {
                        lastEmitDist = 0f
                        trailLayer.emitRocketBoost(nozzle.x, nozzle.y, dx, dy, boost)
                    }
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (moveAnimator !== animation) return
                        moveAnimator = null
                        trailLayer.setBoostPlume(0f, 0f, 0f, 0f, 0f)
                        cursor.rotation = 0f
                        cursor.setLookDirection(0f, 0f)
                        if (sparklesActive) trailLayer.emitBurst(p3.x, p3.y, count = 8)
                        triggerBlinkNow()
                        if (config.dynamicSize) {
                            removeCallbacks(relaxScaleTask)
                            postDelayed(relaxScaleTask, 320L)
                        }
                        ensureParked()
                    }
                })
            }
            moveAnimator = anim
            anim.start()
        }

        private fun triggerBlinkNow() {
            if (!ValueAnimator.areAnimatorsEnabled()) return
            blinkAnimator.cancel()
            blinkAnimator.start()
        }

        private fun placeCursorImmediate(x: Float, y: Float) {
            val edgeMargin = (cursorDp - 3) * d
            flipX = if (x + edgeMargin > width) -1f else 1f
            flipY = if (y + edgeMargin > height) -1f else 1f
            applyCompositeScale()
            cursor.translationX = x - cursor.pivotX
            cursor.translationY = y - cursor.pivotY
            cursor.alpha = 1f
        }

        private fun cancelMove(firePending: Boolean) {
            pendingArrival = if (firePending) pendingArrival else null
            moveAnimator?.let {
                moveAnimator = null
                it.cancel()
            }
            trailLayer.setBoostPlume(0f, 0f, 0f, 0f, 0f)
        }

        fun point(
            x: Float,
            y: Float,
            press: Boolean,
            travelMs: Long,
            onArrived: (() -> Unit)? = null,
        ) {
            if (width == 0 || height == 0) {
                onArrived?.invoke()
                return
            }
            cancelMove(firePending = false)
            removeCallbacks(relaxScaleTask)

            val prev = currentPos ?: destination ?: PointF(x, y)
            destination = PointF(x, y)
            val edgeMargin = (cursorDp - 3) * d
            flipX = if (x + edgeMargin > width) -1f else 1f
            flipY = if (y + edgeMargin > height) -1f else 1f

            val distPx = hypot(x - prev.x, y - prev.y)
            val diagPx = hypot(width.toFloat(), height.toFloat()).coerceAtLeast(1f)
            val scaledMs = (65f + (distPx / diagPx) * 65f).toLong().coerceIn(65L, 130L)
            val effectiveMs = when {
                travelMs <= 0L || cursor.alpha == 0f || distPx < 4f -> 0L
                config.animation == ApiKeyStore.CursorAnimation.SNAPPY -> minOf(scaledMs, 50L)
                config.animation == ApiKeyStore.CursorAnimation.SPRING -> minOf(scaledMs + 25L, 150L)
                else -> minOf(scaledMs, maxOf(65L, travelMs))
            }

            if (effectiveMs <= 0L) {
                currentPos = PointF(x, y)
                livingScale = if (config.dynamicSize) (if (press) LAND_SCALE else REST_SCALE) else 1f
                breathScale = 1f
                placeCursorImmediate(x, y)
                cursor.rotation = 0f
                cursor.setLookDirection(0f, 0f)
                if (press) {
                    triggerTapFeedback(x, y)
                } else if (config.dynamicSize) {
                    postDelayed(relaxScaleTask, 320L)
                }
                onArrived?.invoke()
                return
            }

            val startX = prev.x
            val startY = prev.y
            val dxTotal = x - startX
            val dyTotal = y - startY
            val curveOffset = (distPx * 0.08f).coerceAtMost(32f * d) * if (dxTotal >= 0f) -1f else 1f
            val ctrlX = (startX + x) * 0.5f - (dyTotal / distPx.coerceAtLeast(1f)) * curveOffset
            val ctrlY = (startY + y) * 0.5f + (dxTotal / distPx.coerceAtLeast(1f)) * curveOffset

            cursor.alpha = 1f
            breathScale = 1f
            if (idleSway.isStarted) {
                notifyIdleMove(if (press) maxOf(effectiveMs, 190L) else effectiveMs)
            }
            scaleAnimator?.cancel()
            if (config.dynamicSize) {
                livingScale = FLIGHT_SCALE
            }
            applyCompositeScale()
            pendingArrival = onArrived

            var lastX = startX
            var lastY = startY
            var stepDist = 0f
            var finishedNaturally = false
            val interpolator = if (config.animation == ApiKeyStore.CursorAnimation.SPRING) spring else glide

            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = effectiveMs
                this.interpolator = interpolator
                addUpdateListener { va ->
                    val t = va.animatedValue as Float
                    val clampedT = t.coerceIn(0f, 1f)
                    val u = 1f - t
                    val cx = u * u * startX + 2f * u * t * ctrlX + t * t * x
                    val cy = u * u * startY + 2f * u * t * ctrlY + t * t * y
                    val stepDx = cx - lastX
                    val stepDy = cy - lastY
                    lastX = cx
                    lastY = cy
                    currentPos = PointF(cx, cy)

                    if (config.dynamicSize) {
                        val arriveTarget = if (press) LAND_SCALE else 1.02f
                        livingScale = if (clampedT > 0.68f) {
                            val landT = (clampedT - 0.68f) / 0.32f
                            FLIGHT_SCALE + (arriveTarget - FLIGHT_SCALE) * landT
                        } else {
                            FLIGHT_SCALE
                        }
                        applyCompositeScale()
                    }

                    cursor.translationX = cx - cursor.pivotX
                    cursor.translationY = cy - cursor.pivotY
                    cursor.rotation = ((dxTotal / width) * 20f * (1f - clampedT)).coerceIn(-16f, 16f)
                    cursor.setLookDirection(dxTotal, dyTotal)

                    val boost = (0.35f + 0.65f * sin(clampedT * PI).toFloat()).coerceIn(0f, 1f)
                    val nozzle = computeTailNozzle(cx, cy)
                    if (trailActive) {
                        trailLayer.setBoostPlume(nozzle.x, nozzle.y, -stepDx, -stepDy, boost)
                    }
                    stepDist += hypot(stepDx, stepDy)
                    if (trailActive && stepDist >= 6.5f * d) {
                        stepDist = 0f
                        trailLayer.emitRocketBoost(nozzle.x, nozzle.y, stepDx, stepDy, boost)
                    }
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationCancel(animation: Animator) {
                        finishedNaturally = false
                        pendingArrival = null
                        trailLayer.setBoostPlume(0f, 0f, 0f, 0f, 0f)
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (moveAnimator !== animation) return
                        moveAnimator = null
                        trailLayer.setBoostPlume(0f, 0f, 0f, 0f, 0f)
                        if (!finishedNaturally) return
                        currentPos = PointF(x, y)
                        cursor.rotation = 0f
                        cursor.setLookDirection(0f, 0f)
                        val callback = pendingArrival
                        pendingArrival = null
                        if (press) {
                            triggerTapFeedback(x, y)
                        } else if (config.dynamicSize) {
                            removeCallbacks(relaxScaleTask)
                            postDelayed(relaxScaleTask, 320L)
                        }
                        callback?.invoke()
                    }
                })
            }
            finishedNaturally = true
            moveAnimator = anim
            anim.start()
        }

        private fun triggerTapFeedback(x: Float, y: Float) {
            if (sparklesActive) {
                trailLayer.emitBurst(x, y, count = 14)
            }
            triggerBlinkNow()
            if (config.dynamicSize) {
                livingScale = LAND_SCALE
                applyCompositeScale()
                removeCallbacks(relaxScaleTask)
                postDelayed(relaxScaleTask, 400L)
            }
            if (!config.tapPulse) return

            pulse.animate().cancel()
            pulse.translationX = x - 31 * d
            pulse.translationY = y - 31 * d
            pulse.alpha = 1f
            pulse.scaleX = 0.25f
            pulse.scaleY = 0.25f
            pulse.animate().scaleX(1.12f).scaleY(1.12f).alpha(0f).setDuration(300L).start()

            val targetScale = if (config.dynamicSize) LAND_SCALE else 1f
            cursor.scaleX = flipX * targetScale * 0.80f
            cursor.scaleY = flipY * targetScale * 0.72f
            cursor.animate()
                .scaleX(flipX * targetScale)
                .scaleY(flipY * targetScale)
                .setDuration(190L)
                .setInterpolator(OvershootInterpolator(2.1f))
                .start()
        }

        private companion object {
            const val REST_SCALE = 0.78f
            const val FLIGHT_SCALE = 0.74f
            const val LAND_SCALE = 1.18f
        }
    }

    /** Draws the friendly NexusNav cursor vector with catchlight blinking eyes & soft glow halo. */
    private class CursorGlyphView(
        context: Context,
        private val fillColor: Int,
        private val glowHalo: Boolean,
    ) : View(context) {
        private var blinkAmount = 0f
        private var lookX = 0f
        private var lookY = 0f
        private var targetLookX = 0f
        private var targetLookY = 0f

        private val cursorPath = Path().apply {
            moveTo(4.2f, 9.2f)
            cubicTo(3.1f, 4.6f, 5.4f, 2.6f, 9.6f, 3.7f)
            cubicTo(16.6f, 5.5f, 28.4f, 9.8f, 34.4f, 12.8f)
            cubicTo(38.8f, 15.0f, 39.2f, 19.8f, 34.5f, 21.5f)
            lineTo(26.2f, 24.1f)
            cubicTo(24.3f, 24.7f, 23.4f, 25.5f, 22.6f, 27.2f)
            lineTo(18.9f, 35.6f)
            cubicTo(16.9f, 39.9f, 12.2f, 40.3f, 10.2f, 35.4f)
            cubicTo(7.7f, 29.1f, 5.4f, 17.2f, 4.2f, 9.2f)
            close()
        }
        private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5.4f
            color = (fillColor and 0x00FFFFFF) or 0x55000000
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.3f
            strokeJoin = Paint.Join.ROUND
            color = if (fillColor == Color.WHITE) 0xFF161522.toInt() else Color.WHITE
        }
        private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFF161522.toInt()
        }
        private val catchlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xE6FFFFFF.toInt()
        }
        private val blinkLidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
            strokeCap = Paint.Cap.ROUND
            color = 0xFF161522.toInt()
        }
        private val lidPath = Path()

        fun setBlink(amount: Float) {
            blinkAmount = amount.coerceIn(0f, 1f)
            invalidate()
        }

        fun setLookDirection(dx: Float, dy: Float) {
            val mag = hypot(dx, dy)
            if (mag < 0.25f) {
                targetLookX = 0f
                targetLookY = 0f
            } else {
                targetLookX = (dx / mag) * 1.15f
                targetLookY = (dy / mag) * 0.85f
            }
            lookX += (targetLookX - lookX) * 0.45f
            lookY += (targetLookY - lookY) * 0.45f
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (width <= 0 || height <= 0) return
            canvas.save()
            canvas.scale(width / 44f, height / 44f)
            if (glowHalo) {
                canvas.drawPath(cursorPath, auraPaint)
            }
            canvas.drawPath(cursorPath, fillPaint)
            canvas.drawPath(cursorPath, strokePaint)

            val openness = (1f - blinkAmount).coerceIn(0f, 1f)
            if (openness < 0.26f) {
                // Soft curved happy blink lid arc
                lidPath.reset()
                lidPath.moveTo(12.2f + lookX, 16.4f + lookY)
                lidPath.quadTo(14.3f + lookX, 17.6f + lookY, 16.3f + lookX, 16.4f + lookY)
                canvas.drawPath(lidPath, blinkLidPaint)

                lidPath.reset()
                lidPath.moveTo(19.2f + lookX, 16.4f + lookY)
                lidPath.quadTo(21.3f + lookX, 17.6f + lookY, 23.3f + lookX, 16.4f + lookY)
                canvas.drawPath(lidPath, blinkLidPaint)
            } else {
                val halfH = 2.65f * openness
                val cy = 16.5f + lookY
                canvas.drawOval(RectF(12.5f + lookX, cy - halfH, 16.1f + lookX, cy + halfH), eyePaint)
                canvas.drawOval(RectF(19.5f + lookX, cy - halfH, 23.1f + lookX, cy + halfH), eyePaint)
                if (openness > 0.55f) {
                    canvas.drawCircle(13.6f + lookX, cy - halfH * 0.38f, 0.58f, catchlightPaint)
                    canvas.drawCircle(20.6f + lookX, cy - halfH * 0.38f, 0.58f, catchlightPaint)
                }
            }
            canvas.restore()
        }
    }

    /**
     * Renders continuous Genie hover sparkles & directional physics-driven Rocket Boost exhaust
     * (glowing thruster plume + high-velocity chingari sparks + 4-point twinkling stars).
     */
    private class TrailOverlayView(
        context: Context,
        private val tint: Int,
        private val genieSparkles: Boolean,
    ) : View(context) {
        private enum class Kind { STAR, CHINGARI, ORB }

        private data class Particle(
            var x: Float,
            var y: Float,
            val vx: Float,
            val vy: Float,
            val radius: Float,
            val kind: Kind,
            val color: Int,
            val rotStart: Float,
            val rotSpeed: Float,
            val bornMs: Long,
            val lifeMs: Long,
        )

        private val d = resources.displayMetrics.density
        private val particles = mutableListOf<Particle>()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val plumePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val starPath = Path()

        private var plumeX = 0f
        private var plumeY = 0f
        private var plumeDirX = 0f
        private var plumeDirY = 0f
        private var plumePower = 0f

        private val tick = object : Runnable {
            override fun run() {
                val now = android.os.SystemClock.uptimeMillis()
                particles.removeAll { now - it.bornMs >= it.lifeMs }
                invalidate()
                if (particles.isNotEmpty() || plumePower > 0.05f) postDelayed(this, 16L)
            }
        }

        private fun pickGenieColor(): Int = when (Random.nextInt(4)) {
            0 -> 0xFFFFE57F.toInt() // Warm Genie gold starlight
            1 -> 0xFF64F4FF.toInt() // Aladdin Genie cyan aura
            2 -> Color.WHITE
            else -> tint
        }

        private fun pickRocketColor(): Int = when (Random.nextInt(4)) {
            0 -> 0xFFFFD54F.toInt() // Bright rocket gold spark
            1 -> 0xFFFF8A3D.toInt() // Hot ember chingari orange
            2 -> 0xFF64F4FF.toInt() // Genie cyan plasma
            else -> Color.WHITE
        }

        fun setBoostPlume(nx: Float, ny: Float, dirX: Float, dirY: Float, power: Float) {
            val mag = hypot(dirX, dirY)
            if (power <= 0.05f || mag < 0.01f) {
                plumePower = 0f
            } else {
                plumeX = nx
                plumeY = ny
                plumeDirX = dirX / mag
                plumeDirY = dirY / mag
                plumePower = power.coerceIn(0f, 1f)
            }
            invalidate()
        }

        /** Continuous multi-layer hover lift sparks + Genie shimmer behind the parked cursor tail. */
        fun emitHoverPlume(nx: Float, ny: Float, dirX: Float, dirY: Float) {
            val now = android.os.SystemClock.uptimeMillis()
            val layers = listOf(Kind.ORB, Kind.CHINGARI, Kind.STAR)
            for (i in layers.indices) {
                val kind = if (i == 2 && Random.nextFloat() < 0.72f) Kind.STAR else layers[i]
                val fan = (Random.nextFloat() - 0.5f) * 0.85f
                val speed = (0.38f + Random.nextFloat() * 0.45f) * d
                particles.add(
                    Particle(
                        x = nx + (Random.nextFloat() - 0.5f) * 4.5f * d,
                        y = ny + (Random.nextFloat() - 0.5f) * 4.5f * d,
                        vx = (dirX * speed - dirY * fan * 0.45f * d),
                        vy = (dirY * speed + dirX * fan * 0.45f * d),
                        radius = when (kind) {
                            Kind.STAR -> (Random.nextFloat() * 2.6f + 4.4f) * d
                            Kind.CHINGARI -> (Random.nextFloat() * 2.0f + 2.4f) * d
                            Kind.ORB -> (Random.nextFloat() * 1.8f + 2.2f) * d
                        },
                        kind = kind,
                        color = if (kind == Kind.CHINGARI) pickRocketColor() else pickGenieColor(),
                        rotStart = Random.nextFloat() * 90f,
                        rotSpeed = (Random.nextFloat() - 0.5f) * 2.0f,
                        bornMs = now,
                        lifeMs = when (kind) {
                            Kind.STAR -> 580L
                            Kind.CHINGARI -> 420L
                            Kind.ORB -> 500L
                        },
                    ),
                )
            }
            trimAndSchedule()
        }

        /** Dense directional rocket chingari + Genie stars + nebula orbs shooting opposite travel. */
        fun emitRocketBoost(nx: Float, ny: Float, moveDx: Float, moveDy: Float, power: Float) {
            val now = android.os.SystemClock.uptimeMillis()
            if (genieSparkles) {
                val mag = hypot(moveDx, moveDy).coerceAtLeast(1f)
                val backX = -moveDx / mag
                val backY = -moveDy / mag
                val perpX = -backY
                val perpY = backX
                val count = if (power > 0.55f) 7 else 5
                repeat(count) { idx ->
                    val kind = when (idx % 3) {
                        0 -> Kind.CHINGARI
                        1 -> Kind.STAR
                        else -> Kind.ORB
                    }
                    val fan = (Random.nextFloat() - 0.5f) * 1.2f
                    val jetSpeed = (0.95f + power * 1.35f + Random.nextFloat() * 0.65f) * d
                    particles.add(
                        Particle(
                            x = nx + (Random.nextFloat() - 0.5f) * 7f * d,
                            y = ny + (Random.nextFloat() - 0.5f) * 7f * d,
                            vx = (backX * jetSpeed + perpX * fan * jetSpeed * 0.62f),
                            vy = (backY * jetSpeed + perpY * fan * jetSpeed * 0.62f),
                            radius = when (kind) {
                                Kind.STAR -> (Random.nextFloat() * 4.0f + 5.6f) * d
                                Kind.CHINGARI -> (Random.nextFloat() * 3.2f + 4.0f) * d
                                Kind.ORB -> (Random.nextFloat() * 2.2f + 2.4f) * d
                            },
                            kind = kind,
                            color = if (kind == Kind.CHINGARI) pickRocketColor() else pickGenieColor(),
                            rotStart = Random.nextFloat() * 90f,
                            rotSpeed = (Random.nextFloat() - 0.5f) * 3.0f,
                            bornMs = now,
                            lifeMs = when (kind) {
                                Kind.STAR -> 640L
                                Kind.CHINGARI -> 420L
                                Kind.ORB -> 500L
                            },
                        ),
                    )
                }
            } else {
                particles.add(
                    Particle(
                        x = nx,
                        y = ny,
                        vx = 0f,
                        vy = 0f,
                        radius = 5.4f * d,
                        kind = Kind.ORB,
                        color = tint,
                        rotStart = 0f,
                        rotSpeed = 0f,
                        bornMs = now,
                        lifeMs = 340L,
                    ),
                )
            }
            trimAndSchedule()
        }

        fun emitBurst(x: Float, y: Float, count: Int) {
            val now = android.os.SystemClock.uptimeMillis()
            for (i in 0 until count) {
                val angle = (2.0 * PI * i / count) + Random.nextDouble(-0.25, 0.25)
                val speed = (0.75f + Random.nextFloat() * 0.9f) * d
                val kind = if (i % 2 == 0) Kind.STAR else Kind.CHINGARI
                particles.add(
                    Particle(
                        x = x,
                        y = y,
                        vx = (cos(angle) * speed).toFloat(),
                        vy = (sin(angle) * speed).toFloat(),
                        radius = (if (kind == Kind.STAR) 7.0f else 3.8f) * d,
                        kind = kind,
                        color = if (kind == Kind.STAR) pickGenieColor() else pickRocketColor(),
                        rotStart = Random.nextFloat() * 60f,
                        rotSpeed = 1.7f,
                        bornMs = now,
                        lifeMs = 480L,
                    ),
                )
            }
            trimAndSchedule()
        }

        private fun trimAndSchedule() {
            if (particles.size > MAX_PARTICLES) {
                particles.subList(0, particles.size - MAX_PARTICLES).clear()
            }
            removeCallbacks(tick)
            post(tick)
        }

        fun clear() {
            plumePower = 0f
            removeCallbacks(tick)
            if (particles.isNotEmpty()) {
                particles.clear()
                invalidate()
            }
        }

        override fun onDetachedFromWindow() {
            clear()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            // Draw 3-layer shimmering rocket booster exhaust behind tail during acceleration
            if (plumePower > 0.05f && genieSparkles) {
                val flicker = 0.88f + Random.nextFloat() * 0.24f
                val len = (18f + 24f * plumePower) * d * flicker
                plumePaint.strokeWidth = 13.5f * d * plumePower
                plumePaint.color = (0x0064F4FF) or ((plumePower * 105).toInt() shl 24)
                canvas.drawLine(plumeX, plumeY, plumeX + plumeDirX * len, plumeY + plumeDirY * len, plumePaint)

                val midLen = len * 0.72f
                plumePaint.strokeWidth = 8.0f * d * plumePower
                plumePaint.color = (0x00FFB300) or ((plumePower * 165).toInt() shl 24)
                canvas.drawLine(plumeX, plumeY, plumeX + plumeDirX * midLen, plumeY + plumeDirY * midLen, plumePaint)

                val coreLen = len * 0.44f
                plumePaint.strokeWidth = 3.6f * d * plumePower
                plumePaint.color = (0x00FFFFFF) or ((plumePower * 225).toInt() shl 24)
                canvas.drawLine(plumeX, plumeY, plumeX + plumeDirX * coreLen, plumeY + plumeDirY * coreLen, plumePaint)
            }

            if (particles.isEmpty()) return
            val now = android.os.SystemClock.uptimeMillis()
            for (p in particles) {
                val age = ((now - p.bornMs).toFloat() / p.lifeMs).coerceIn(0f, 1f)
                // Quadratic air-drag easing: fast initial exhaust speed that gently decelerates
                val travel = 28f * (age * (1.45f - 0.45f * age))
                val px = p.x + p.vx * travel
                val py = p.y + p.vy * travel + (age * age * 4.5f * d)
                val twinkle = when (p.kind) {
                    Kind.STAR -> (1f - age) * (0.72f + 0.28f * sin(age * 16f))
                    Kind.CHINGARI -> (1f - age * age)
                    Kind.ORB -> (1f - age)
                }
                val alpha = (twinkle.coerceIn(0f, 1f) * 240).toInt()
                if (alpha <= 0) continue

                when (p.kind) {
                    Kind.STAR -> {
                        val r = p.radius * (1.1f - age * 0.45f)
                        canvas.save()
                        canvas.translate(px, py)
                        canvas.rotate(p.rotStart + age * 120f * p.rotSpeed)
                        paint.color = (p.color and 0x00FFFFFF) or ((alpha * 0.28f).toInt() shl 24)
                        canvas.drawCircle(0f, 0f, r * 0.9f, paint)
                        paint.color = (p.color and 0x00FFFFFF) or (alpha shl 24)
                        drawFourPointStar(canvas, r, paint)
                        val coreAlpha = (alpha * 0.9f).toInt()
                        paint.color = (0x00FFFFFF) or (coreAlpha shl 24)
                        drawFourPointStar(canvas, r * 0.45f, paint)
                        canvas.restore()
                    }
                    Kind.CHINGARI -> {
                        val vMag = hypot(p.vx, p.vy).coerceAtLeast(0.1f)
                        val streak = p.radius * (1.65f - age * 0.75f)
                        val sx = px - (p.vx / vMag) * streak
                        val sy = py - (p.vy / vMag) * streak
                        sparkPaint.strokeWidth = (2.8f - age * 1.2f).coerceAtLeast(1.1f) * d
                        sparkPaint.color = (p.color and 0x00FFFFFF) or (alpha shl 24)
                        canvas.drawLine(sx, sy, px, py, sparkPaint)
                    }
                    Kind.ORB -> {
                        val r = p.radius * (1f - age * 0.5f)
                        paint.color = (p.color and 0x00FFFFFF) or ((alpha * 0.78f).toInt() shl 24)
                        canvas.drawCircle(px, py, r, paint)
                    }
                }
            }
        }

        private fun drawFourPointStar(canvas: Canvas, r: Float, paint: Paint) {
            val inner = r * 0.26f
            starPath.reset()
            starPath.moveTo(0f, -r)
            starPath.lineTo(inner, -inner)
            starPath.lineTo(r, 0f)
            starPath.lineTo(inner, inner)
            starPath.lineTo(0f, r)
            starPath.lineTo(-inner, inner)
            starPath.lineTo(-r, 0f)
            starPath.lineTo(-inner, -inner)
            starPath.close()
            canvas.drawPath(starPath, paint)
        }

        private companion object {
            const val MAX_PARTICLES = 150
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
