package com.example.mycompose.mouse.accessibility

import com.example.mycompose.mouse.live.GeminiLiveProtocol
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Generates clean, well-proportioned multi-stroke outlines in normalized 0..1000 coordinates
 * with per-stroke curve vs crisp-corner hints so smartboard/whiteboard drawings (cat, dog,
 * house, car, etc.) render accurately without rounding off sharp corners or dropping seams.
 */
object ShapeGenerator {

    data class StrokeSpec(
        val points: List<Pair<Int, Int>>,
        val smooth: Boolean,
    )

    data class GeneratedShape(
        val strokes: List<StrokeSpec>,
    )

    val SUPPORTED_SHAPES = setOf(
        "cat",
        "dog",
        "house",
        "car",
        "fish",
        "cloud",
        "star",
        "heart",
        "circle",
        "square",
        "triangle",
        "smiley",
        "tree",
        "sun",
        "flower",
        "arrow",
    )

    fun normalizeName(raw: String): String {
        val q = raw.trim().lowercase()
        return when (q) {
            "billi", "kitty", "kitten" -> "cat"
            "kutta", "puppy" -> "dog"
            "ghar", "home" -> "house"
            "gaadi", "gadi", "vehicle" -> "car"
            "machli", "machhli" -> "fish"
            "badal" -> "cloud"
            "sitara", "taara" -> "star"
            "dil" -> "heart"
            "gol", "gola", "oval" -> "circle"
            "chaukona", "box", "rect", "rectangle" -> "square"
            "tikona" -> "triangle"
            "smile", "face", "emoji" -> "smiley"
            "ped", "plant" -> "tree"
            "suraj" -> "sun"
            "phool" -> "flower"
            else -> q
        }
    }

    fun generate(
        rawShape: String,
        cx: Int,
        cy: Int,
        size: Int,
        screenWidth: Int = 0,
        screenHeight: Int = 0,
    ): GeneratedShape? {
        val name = normalizeName(rawShape)
        if (name !in SUPPORTED_SHAPES) return null
        val r = (size.coerceIn(80, 450) / 2f)
        val fx = cx.toFloat()
        val fy = cy.toFloat()
        // Keep physical proportions square/circular even on tall 20:9 phone screens.
        val (rxScale, ryScale) = if (screenWidth > 0 && screenHeight > 0 && screenWidth != screenHeight) {
            val minDim = minOf(screenWidth, screenHeight).toFloat()
            (r * (minDim / screenWidth.toFloat())) to (r * (minDim / screenHeight.toFloat()))
        } else {
            r to r
        }

        fun pt(nx: Float, ny: Float): Pair<Int, Int> {
            val x = (fx + nx * rxScale).roundToInt().coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX)
            val y = (fy + ny * ryScale).roundToInt().coerceIn(0, GeminiLiveProtocol.NORMALIZED_MAX)
            return x to y
        }

        fun arc(
            acx: Float,
            acy: Float,
            rx: Float,
            ry: Float,
            startDeg: Float,
            endDeg: Float,
            steps: Int,
        ): List<Pair<Int, Int>> {
            val out = ArrayList<Pair<Int, Int>>(steps + 1)
            for (i in 0..steps) {
                val deg = startDeg + (endDeg - startDeg) * (i.toFloat() / steps)
                val rad = deg * (PI.toFloat() / 180f)
                out.add(pt(acx + cos(rad) * rx, acy + sin(rad) * ry))
            }
            return out
        }

        fun closedOval(acx: Float, acy: Float, rx: Float, ry: Float, steps: Int = 24): List<Pair<Int, Int>> =
            arc(acx, acy, rx, ry, -90f, 282f, steps)

        fun smooth(pts: List<Pair<Int, Int>>) = StrokeSpec(pts, smooth = true)
        fun crisp(pts: List<Pair<Int, Int>>) = StrokeSpec(pts, smooth = false)

        return when (name) {
            "circle" -> GeneratedShape(listOf(smooth(closedOval(0f, 0f, 1f, 1f, 28))))

            "square" -> GeneratedShape(
                listOf(
                    crisp(listOf(pt(-1f, -1f), pt(1f, -1f), pt(1f, 1f), pt(-1f, 1f), pt(-1f, -1f))),
                ),
            )

            "triangle" -> GeneratedShape(
                listOf(
                    crisp(listOf(pt(0f, -1f), pt(1f, 0.9f), pt(-1f, 0.9f), pt(0f, -1f))),
                ),
            )

            "arrow" -> GeneratedShape(
                listOf(
                    crisp(listOf(pt(-1f, 0f), pt(0.95f, 0f))),
                    crisp(listOf(pt(0.45f, -0.45f), pt(0.95f, 0f), pt(0.45f, 0.45f))),
                ),
            )

            "star" -> {
                val pts = ArrayList<Pair<Int, Int>>(11)
                for (i in 0..10) {
                    val rad = (-90f + i * 36f) * (PI.toFloat() / 180f)
                    val radius = if (i % 2 == 0) 1f else 0.42f
                    pts.add(pt(cos(rad) * radius, sin(rad) * radius))
                }
                GeneratedShape(listOf(crisp(pts)))
            }

            "heart" -> {
                val pts = ArrayList<Pair<Int, Int>>(31)
                for (i in 0..30) {
                    val t = (i.toFloat() / 28f) * 2f * PI.toFloat()
                    val hx = 16f * sin(t) * sin(t) * sin(t)
                    val hy = -(13f * cos(t) - 5f * cos(2f * t) - 2f * cos(3f * t) - cos(4f * t))
                    pts.add(pt(hx / 17f, hy / 17f))
                }
                GeneratedShape(listOf(smooth(pts)))
            }

            "smiley" -> GeneratedShape(
                listOf(
                    smooth(closedOval(0f, 0f, 1f, 1f, 28)),
                    smooth(closedOval(-0.36f, -0.24f, 0.11f, 0.12f, 10)),
                    smooth(closedOval(0.36f, -0.24f, 0.11f, 0.12f, 10)),
                    smooth(arc(0f, 0.08f, 0.54f, 0.44f, 20f, 160f, 14)),
                ),
            )

            "cloud" -> GeneratedShape(
                listOf(
                    smooth(
                        listOf(
                            pt(-0.68f, 0.36f),
                            pt(-0.92f, 0.22f),
                            pt(-0.88f, -0.10f),
                            pt(-0.56f, -0.22f),
                            pt(-0.32f, -0.52f),
                            pt(0.08f, -0.56f),
                            pt(0.38f, -0.32f),
                            pt(0.74f, -0.24f),
                            pt(0.92f, 0.04f),
                            pt(0.78f, 0.36f),
                            pt(-0.68f, 0.36f),
                        ),
                    ),
                ),
            )

            "fish" -> GeneratedShape(
                listOf(
                    smooth(arc(-0.08f, 0f, 0.72f, 0.52f, 180f, 360f, 14)),
                    smooth(arc(-0.08f, 0f, 0.72f, 0.52f, 0f, 180f, 14)),
                    crisp(listOf(pt(0.62f, 0f), pt(0.98f, -0.44f), pt(0.98f, 0.44f), pt(0.62f, 0f))),
                    smooth(closedOval(-0.46f, -0.12f, 0.09f, 0.09f, 10)),
                ),
            )

            "car" -> GeneratedShape(
                listOf(
                    crisp(listOf(pt(-0.92f, 0.05f), pt(0.92f, 0.05f), pt(0.92f, 0.46f), pt(-0.92f, 0.46f), pt(-0.92f, 0.05f))),
                    crisp(listOf(pt(-0.56f, 0.05f), pt(-0.34f, -0.42f), pt(0.36f, -0.42f), pt(0.58f, 0.05f))),
                    crisp(listOf(pt(0.02f, -0.42f), pt(0.02f, 0.05f))),
                    smooth(closedOval(-0.48f, 0.52f, 0.22f, 0.22f, 16)),
                    smooth(closedOval(0.48f, 0.52f, 0.22f, 0.22f, 16)),
                ),
            )

            "house" -> GeneratedShape(
                listOf(
                    crisp(listOf(pt(-0.76f, -0.08f), pt(0.76f, -0.08f), pt(0.76f, 0.94f), pt(-0.76f, 0.94f), pt(-0.76f, -0.08f))),
                    crisp(listOf(pt(-0.94f, -0.08f), pt(0f, -0.94f), pt(0.94f, -0.08f))),
                    crisp(listOf(pt(-0.18f, 0.94f), pt(-0.18f, 0.34f), pt(0.18f, 0.34f), pt(0.18f, 0.94f))),
                    crisp(listOf(pt(-0.58f, 0.14f), pt(-0.30f, 0.14f), pt(-0.30f, 0.44f), pt(-0.58f, 0.44f), pt(-0.58f, 0.14f))),
                    crisp(listOf(pt(0.30f, 0.14f), pt(0.58f, 0.14f), pt(0.58f, 0.44f), pt(0.30f, 0.44f), pt(0.30f, 0.14f))),
                ),
            )

            "sun" -> {
                val strokes = mutableListOf(smooth(closedOval(0f, 0f, 0.50f, 0.50f, 22)))
                for (i in 0 until 8) {
                    val rad = (i * 45f) * (PI.toFloat() / 180f)
                    strokes.add(
                        crisp(
                            listOf(
                                pt(cos(rad) * 0.66f, sin(rad) * 0.66f),
                                pt(cos(rad) * 0.98f, sin(rad) * 0.98f),
                            ),
                        ),
                    )
                }
                GeneratedShape(strokes)
            }

            "tree" -> GeneratedShape(
                listOf(
                    crisp(listOf(pt(-0.16f, 0.24f), pt(-0.16f, 0.94f), pt(0.16f, 0.94f), pt(0.16f, 0.24f))),
                    smooth(closedOval(0f, -0.32f, 0.66f, 0.56f, 24)),
                    smooth(arc(-0.42f, -0.02f, 0.36f, 0.32f, 60f, 250f, 12)),
                    smooth(arc(0.42f, -0.02f, 0.36f, 0.32f, -70f, 120f, 12)),
                ),
            )

            "flower" -> {
                val strokes = mutableListOf(
                    smooth(closedOval(0f, -0.16f, 0.24f, 0.24f, 16)),
                    crisp(listOf(pt(0f, 0.10f), pt(0f, 0.96f))),
                    crisp(listOf(pt(0f, 0.66f), pt(0.38f, 0.44f), pt(0.20f, 0.74f), pt(0f, 0.66f))),
                )
                for (i in 0 until 6) {
                    val rad = (i * 60f) * (PI.toFloat() / 180f)
                    strokes.add(
                        smooth(closedOval(cos(rad) * 0.46f, -0.16f + sin(rad) * 0.46f, 0.22f, 0.22f, 12)),
                    )
                }
                GeneratedShape(strokes)
            }

            "cat" -> GeneratedShape(
                listOf(
                    smooth(closedOval(0f, -0.34f, 0.44f, 0.38f, 24)),
                    crisp(listOf(pt(-0.37f, -0.58f), pt(-0.46f, -0.96f), pt(-0.12f, -0.70f))),
                    crisp(listOf(pt(0.12f, -0.70f), pt(0.46f, -0.96f), pt(0.37f, -0.58f))),
                    smooth(closedOval(-0.17f, -0.40f, 0.085f, 0.095f, 10)),
                    smooth(closedOval(0.17f, -0.40f, 0.085f, 0.095f, 10)),
                    crisp(listOf(pt(-0.07f, -0.25f), pt(0.07f, -0.25f), pt(0f, -0.17f), pt(-0.07f, -0.25f))),
                    crisp(listOf(pt(-0.26f, -0.24f), pt(-0.62f, -0.30f))),
                    crisp(listOf(pt(-0.26f, -0.16f), pt(-0.62f, -0.16f))),
                    crisp(listOf(pt(0.26f, -0.24f), pt(0.62f, -0.30f))),
                    crisp(listOf(pt(0.26f, -0.16f), pt(0.62f, -0.16f))),
                    smooth(arc(0f, 0.46f, 0.42f, 0.48f, -52f, 232f, 20)),
                    smooth(listOf(pt(0.38f, 0.72f), pt(0.74f, 0.62f), pt(0.88f, 0.34f), pt(0.76f, 0.14f))),
                ),
            )

            "dog" -> GeneratedShape(
                listOf(
                    smooth(closedOval(-0.18f, -0.36f, 0.38f, 0.34f, 22)),
                    smooth(listOf(pt(-0.48f, -0.52f), pt(-0.76f, -0.28f), pt(-0.66f, -0.02f), pt(-0.46f, -0.18f))),
                    smooth(listOf(pt(0.12f, -0.52f), pt(0.34f, -0.28f), pt(0.26f, -0.04f), pt(0.10f, -0.18f))),
                    smooth(closedOval(-0.30f, -0.44f, 0.085f, 0.085f, 10)),
                    smooth(closedOval(-0.04f, -0.44f, 0.085f, 0.085f, 10)),
                    smooth(closedOval(-0.18f, -0.22f, 0.18f, 0.12f, 12)),
                    crisp(listOf(pt(-0.24f, -0.28f), pt(-0.12f, -0.28f), pt(-0.18f, -0.21f), pt(-0.24f, -0.28f))),
                    crisp(
                        listOf(
                            pt(-0.24f, -0.02f),
                            pt(-0.36f, 0.54f),
                            pt(-0.36f, 0.92f),
                            pt(-0.18f, 0.92f),
                            pt(-0.16f, 0.58f),
                            pt(0.32f, 0.58f),
                            pt(0.34f, 0.92f),
                            pt(0.52f, 0.92f),
                            pt(0.52f, 0.24f),
                            pt(0.08f, -0.04f),
                        ),
                    ),
                    smooth(listOf(pt(0.52f, 0.26f), pt(0.84f, 0.06f), pt(0.94f, -0.16f))),
                ),
            )

            else -> return null
        }
    }
}
