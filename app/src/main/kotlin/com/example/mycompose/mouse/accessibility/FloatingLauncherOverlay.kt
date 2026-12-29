package com.example.mycompose.mouse.accessibility

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
import android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
import android.view.animation.OvershootInterpolator
import android.widget.Toast
import com.example.mycompose.mouse.auth.ApiKeyStore
import com.example.mycompose.mouse.capture.LiveSessionService
import com.example.mycompose.mouse.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Persistent edge-snapping floating launcher button hosted by [ControlAccessibilityService].
 * - Single tap: subtle bounce + short hint ("Double-tap to start/stop Mouse").
 * - Double tap: immediately activates Mouse (or stops it if already running).
 * - Drag: freely repositions vertically and snaps cleanly to left or right edge.
 */
internal class FloatingLauncherOverlay(
    private val service: AccessibilityService,
    private val keyStore: ApiKeyStore,
) : AutoCloseable {

    private val wm = service.getSystemService(WindowManager::class.java)!!
    private val main = Handler(Looper.getMainLooper())
    private val d = service.resources.displayMetrics.density
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var config = keyStore.getCursorConfig()
    private var sessionStatus = LiveSessionService.Status.IDLE
    private var isAdded = false
    private var lastTouchUpAtMs = 0L
    private var touching = false
    private var snapAnimator: ValueAnimator? = null
    private var lastToastAtMs = 0L

    private val sizePx = (54 * d).roundToInt()
    private val marginPx = (10 * d).roundToInt()

    private val layoutParams = WindowManager.LayoutParams(
        sizePx,
        sizePx,
        TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private val buttonView = FloatingButtonView(service)

    init {
        positionFromPrefs()
        refresh()
        scope.launch {
            LiveSessionService.sessionStatus.collect { status ->
                sessionStatus = status
                buttonView.alpha = if (status == LiveSessionService.Status.IDLE) 0.94f else 0.72f
                buttonView.invalidate()
            }
        }
    }

    fun isInteracting(): Boolean =
        touching || (SystemClock.uptimeMillis() - lastTouchUpAtMs < 320L)

    fun refresh() {
        main.post {
            config = keyStore.getCursorConfig()
            buttonView.updateConfig(config)
            if (config.floatingButtonEnabled) {
                attachIfNeeded()
            } else {
                detachIfNeeded()
            }
        }
    }

    private fun attachIfNeeded() {
        if (isAdded) return
        positionFromPrefs()
        runCatching {
            wm.addView(buttonView, layoutParams)
            isAdded = true
        }
    }

    private fun detachIfNeeded() {
        if (!isAdded) return
        snapAnimator?.cancel()
        if (buttonView.parent != null) {
            runCatching { wm.removeViewImmediate(buttonView) }
        }
        isAdded = false
    }

    private fun currentScreenSize(): Pair<Int, Int> {
        val bounds = wm.maximumWindowMetrics.bounds
        return bounds.width().coerceAtLeast(sizePx) to bounds.height().coerceAtLeast(sizePx)
    }

    private fun positionFromPrefs() {
        val (screenW, screenH) = currentScreenSize()
        val (onRight, yRatio) = keyStore.getFloatingButtonPosition()
        layoutParams.x = if (onRight) screenW - sizePx - marginPx else marginPx
        layoutParams.y = (screenH * yRatio).roundToInt().coerceIn(marginPx * 3, screenH - sizePx - marginPx * 4)
    }

    private fun handleDoubleTap() {
        buttonView.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        buttonView.animate().cancel()
        buttonView.scaleX = 0.82f
        buttonView.scaleY = 0.82f
        buttonView.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(OvershootInterpolator(2.2f))
            .start()

        val active = LiveSessionService.activeInstance
        if (active != null) {
            active.endSession("Stopped from floating button")
            return
        }

        val intent = Intent()
            .setClassName(service, "${service.packageName}.WidgetStart")
            .putExtra(MainActivity.EXTRA_STAY_IN_APP, true)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        runCatching { service.startActivity(intent) }
    }

    private fun handleSingleTap() {
        buttonView.animate().cancel()
        buttonView.scaleX = 0.90f
        buttonView.scaleY = 0.90f
        buttonView.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .setInterpolator(OvershootInterpolator(1.8f))
            .start()

        val now = SystemClock.uptimeMillis()
        if (now - lastToastAtMs > 2200L) {
            lastToastAtMs = now
            val msg = if (sessionStatus == LiveSessionService.Status.IDLE) {
                "Double-tap to start Mouse"
            } else {
                "Double-tap to stop Mouse"
            }
            Toast.makeText(service, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun snapToNearestEdge() {
        val (screenW, screenH) = currentScreenSize()
        val centerX = layoutParams.x + sizePx / 2
        val onRight = centerX >= screenW / 2
        val targetX = if (onRight) screenW - sizePx - marginPx else marginPx
        val clampedY = layoutParams.y.coerceIn(marginPx * 3, screenH - sizePx - marginPx * 4)
        layoutParams.y = clampedY
        keyStore.saveFloatingButtonPosition(onRight, clampedY.toFloat() / screenH.toFloat())

        snapAnimator?.cancel()
        val startX = layoutParams.x
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 220L
            interpolator = OvershootInterpolator(1.1f)
            addUpdateListener { va ->
                if (!isAdded) return@addUpdateListener
                layoutParams.x = va.animatedValue as Int
                runCatching { wm.updateViewLayout(buttonView, layoutParams) }
            }
            start()
        }
    }

    override fun close() {
        scope.cancel()
        main.post { detachIfNeeded() }
    }

    private inner class FloatingButtonView(context: Context) : View(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downRawX = 0f
        private var downRawY = 0f
        private var startWinX = 0
        private var startWinY = 0
        private var dragging = false
        private var avatarDrawer: CharacterAvatarDrawer? = CharacterAvatarDrawer.create(config.avatar)
        private var accentColor = config.color.argb

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xE614161F.toInt()
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * d
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val pointerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val pointerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * d
            strokeJoin = Paint.Join.ROUND
            color = Color.WHITE
        }
        private val pointerPath = Path()

        private val gestureDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (!dragging) handleSingleTap()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (!dragging) handleDoubleTap()
                    return true
                }
            },
        )

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            contentDescription = "Mouse floating start button"
        }

        fun updateConfig(newConfig: ApiKeyStore.CursorConfig) {
            avatarDrawer = CharacterAvatarDrawer.create(newConfig.avatar)
            accentColor = newConfig.color.argb
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touching = true
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startWinX = layoutParams.x
                    startWinY = layoutParams.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && hypot(dx, dy) > touchSlop) {
                        dragging = true
                    }
                    if (dragging && isAdded) {
                        val (screenW, screenH) = currentScreenSize()
                        layoutParams.x = (startWinX + dx.roundToInt()).coerceIn(0, screenW - sizePx)
                        layoutParams.y = (startWinY + dy.roundToInt()).coerceIn(marginPx * 2, screenH - sizePx - marginPx * 2)
                        runCatching { wm.updateViewLayout(this, layoutParams) }
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    lastTouchUpAtMs = SystemClock.uptimeMillis()
                    if (dragging) {
                        dragging = false
                        snapToNearestEdge()
                        return true
                    }
                }
            }
            return gestureDetector.onTouchEvent(event) || true
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = minOf(w, h) * 0.44f
            val active = sessionStatus != LiveSessionService.Status.IDLE
            val ringColor = if (active) 0xFF14BD79.toInt() else accentColor

            glowPaint.color = (ringColor and 0x00FFFFFF) or 0x33000000
            canvas.drawCircle(cx, cy, r + 3.0f * d, glowPaint)

            canvas.drawCircle(cx, cy, r, bgPaint)
            ringPaint.color = ringColor
            canvas.drawCircle(cx, cy, r - 1.2f * d, ringPaint)

            val drawer = avatarDrawer
            if (drawer != null) {
                val pad = w * 0.16f
                canvas.save()
                canvas.translate(pad, pad * 0.85f)
                drawer.draw(
                    canvas = canvas,
                    width = w - pad * 2f,
                    height = h - pad * 1.7f,
                    state = CharacterAvatarState(
                        fillColor = accentColor,
                        glowHalo = false,
                        mood = if (active) CharacterMood.SPEAKING else CharacterMood.IDLE,
                    ),
                )
                canvas.restore()
            } else {
                val s = w / 44f
                pointerPath.reset()
                pointerPath.moveTo(15f * s, 12f * s)
                pointerPath.lineTo(31f * s, 21f * s)
                pointerPath.lineTo(22f * s, 24f * s)
                pointerPath.lineTo(19f * s, 32f * s)
                pointerPath.close()
                pointerFillPaint.color = ringColor
                canvas.drawPath(pointerPath, pointerFillPaint)
                canvas.drawPath(pointerPath, pointerStrokePaint)
            }
        }
    }
}
