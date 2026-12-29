package com.example.mycompose.mouse.accessibility

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import com.example.mycompose.mouse.auth.ApiKeyStore
import kotlin.math.hypot
import kotlin.math.sqrt

internal enum class CharacterMood {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    DRAGGING,
    CELEBRATING,
}

internal data class CharacterAvatarState(
    val fillColor: Int = 0xFF459DFF.toInt(),
    val glowHalo: Boolean = true,
    val blinkAmount: Float = 0f,
    val lookX: Float = 0f,
    val lookY: Float = 0f,
    val moveAmount: Float = 0f,
    val speechLevel: Float = 0f,
    val speechShape: Float = 0.5f,
    val tapAmount: Float = 0f,
    val snapAmount: Float = 0f,
    val listening: Boolean = false,
    val mood: CharacterMood = CharacterMood.IDLE,
    val moodProgress: Float = 0f,
    val springVelocityX: Float = 0f,
    val springVelocityY: Float = 0f,
    val idlePhase: Float = 0f,
)

/**
 * Common drawing contract and shared kinematics helpers for full-body animated
 * cursor avatars (Genie, Iron Man).
 * Normalized viewport: 100 x 112 with action pointer tip at (14f, 44f).
 */
internal interface CharacterAvatarDrawer {
    fun draw(canvas: Canvas, width: Float, height: Float, state: CharacterAvatarState)

    companion object {
        const val VIEWBOX_W = 100f
        const val VIEWBOX_H = 112f
        const val PIVOT_X_RATIO = 14f / VIEWBOX_W
        const val PIVOT_Y_RATIO = 44f / VIEWBOX_H

        fun create(avatar: ApiKeyStore.CursorAvatar): CharacterAvatarDrawer? = when (avatar) {
            ApiKeyStore.CursorAvatar.ROCKET_POINTER -> null
            ApiKeyStore.CursorAvatar.ALADDIN_GENIE -> GenieCharacterDrawer()
            ApiKeyStore.CursorAvatar.IRON_MAN -> IronManCharacterDrawer()
        }

        fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

        /**
         * Two-bone analytic elbow solver keeping upper/forearm lengths natural as hands
         * gesture, point, or recoil. [bendSign] (+1 or -1) picks the outward elbow side.
         */
        fun solveElbow(
            sx: Float,
            sy: Float,
            hx: Float,
            hy: Float,
            len1: Float,
            len2: Float,
            bendSign: Float,
            out: PointF,
        ) {
            val dx = hx - sx
            val dy = hy - sy
            val rawDist = hypot(dx, dy).coerceAtLeast(0.5f)
            val maxReach = (len1 + len2 - 0.4f).coerceAtLeast(1f)
            val minReach = kotlin.math.abs(len1 - len2) + 0.4f
            val dist = rawDist.coerceIn(minReach, maxReach)
            val ux = dx / rawDist
            val uy = dy / rawDist
            val a = (len1 * len1 - len2 * len2 + dist * dist) / (2f * dist)
            val h = sqrt((len1 * len1 - a * a).coerceAtLeast(0f))
            val px = -uy * bendSign
            val py = ux * bendSign
            out.set(sx + ux * a + px * h, sy + uy * a + py * h)
        }

        fun withAlpha(color: Int, alpha: Int): Int =
            (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

        fun blendColors(c1: Int, c2: Int, ratio: Float): Int {
            val t = ratio.coerceIn(0f, 1f)
            val inv = 1f - t
            val a = (Color.alpha(c1) * inv + Color.alpha(c2) * t).toInt()
            val r = (Color.red(c1) * inv + Color.red(c2) * t).toInt()
            val g = (Color.green(c1) * inv + Color.green(c2) * t).toInt()
            val b = (Color.blue(c1) * inv + Color.blue(c2) * t).toInt()
            return Color.argb(a, r, g, b)
        }
    }
}
