package com.atlas.wake

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.LifecycleOwner
import androidx.activity.ComponentActivity
import io.github.sceneview.SceneView
import io.github.sceneview.node.ModelNode
import io.github.sceneview.math.Rotation
import io.github.sceneview.math.Scale
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * Filament 3D viewer with a cinematic holographic projection stage.
 * The 3D model remains a real interactive SceneView object; the overlay
 * adds animated light, projection rings, scan energy and restrained HUD graphics.
 */
class Atlas3DViewer(private val context: Context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()
    private fun dp(value: Float) = (value * density).toInt()
    private var activeModelNode: ModelNode? = null
    private var originalScale: Scale? = null
    private var zoomFactor = 1f

    /** Voice controls act on the loaded model without closing the projection. */
    fun handleVoiceCommand(command: String): String? {
        val node = activeModelNode ?: return null
        val clean = command.lowercase(Locale.US).replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val current = node.rotation
        when {
            clean in setOf("rotate left", "turn left", "show left", "turn it left") ->
                node.rotation = Rotation(current.x, current.y - 30f, current.z)
            clean in setOf("rotate right", "turn right", "show right", "turn it right") ->
                node.rotation = Rotation(current.x, current.y + 30f, current.z)
            clean in setOf("rotate up", "tilt up", "look up") ->
                node.rotation = Rotation(current.x - 30f, current.y, current.z)
            clean in setOf("rotate down", "tilt down", "look down") ->
                node.rotation = Rotation(current.x + 30f, current.y, current.z)
            clean in setOf("show front", "front view", "front") ->
                node.rotation = Rotation(0f, 0f, 0f)
            clean in setOf("show back", "back view", "back") ->
                node.rotation = Rotation(0f, 180f, 0f)
            clean in setOf("show left side", "left side", "side view left") ->
                node.rotation = Rotation(0f, -90f, 0f)
            clean in setOf("show right side", "right side", "side view right") ->
                node.rotation = Rotation(0f, 90f, 0f)
            clean in setOf("show top", "top view", "look from above") ->
                node.rotation = Rotation(-90f, 0f, 0f)
            clean in setOf("zoom in", "zoom closer", "magnify") -> {
                zoomFactor = (zoomFactor * 1.18f).coerceAtMost(2.5f)
                applyZoom(node)
            }
            clean in setOf("zoom out", "zoom away", "zoom back") -> {
                zoomFactor = (zoomFactor / 1.18f).coerceAtLeast(0.55f)
                applyZoom(node)
            }
            clean in setOf("reset model", "reset view", "reset the model", "reset projection", "restore view") -> {
                node.rotation = Rotation(0f, 0f, 0f)
                zoomFactor = 1f
                applyZoom(node)
            }
            clean in setOf("highlight components", "show internal structure", "dissect it", "show the inside", "explain this part", "identify the components") ->
                return "This model is currently loaded as a single 3D object. Component highlighting and internal dissection need a model with separate labelled parts, so I can't safely identify those yet."
            else -> return null
        }
        return when (clean) {
            "zoom in", "zoom closer", "magnify" -> "Zooming in."
            "zoom out", "zoom away", "zoom back" -> "Zooming out."
            "reset model", "reset view", "reset the model", "reset projection", "restore view" -> "The model view has been reset."
            "show front", "front view", "front" -> "Showing the front view."
            "show back", "back view", "back" -> "Showing the back view."
            "show left side", "left side", "side view left" -> "Showing the left side."
            "show right side", "right side", "side view right" -> "Showing the right side."
            "show top", "top view", "look from above" -> "Showing the top view."
            else -> "Adjusting the 3D projection."
        }
    }

    private fun applyZoom(node: ModelNode) {
        val base = originalScale ?: return
        node.scale = Scale(base.x * zoomFactor, base.y * zoomFactor, base.z * zoomFactor)
    }

    fun createView(title: String, modelUrl: String): View {
        val root = FrameLayout(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(0, 4, 16), Color.rgb(0, 18, 35), Color.rgb(0, 5, 20))
            )
        }

        val scene = try {
            SceneView(context, isOpaque = false).apply {
                // Let Android/SceneView manage SurfaceView composition.
                (context as? ComponentActivity)?.let { lifecycle = it.lifecycle }
                    ?: (context as? LifecycleOwner)?.let { lifecycle = it.lifecycle }
            }
        } catch (error: Exception) {
            root.addView(projectionErrorView("3D renderer could not start."))
            return root
        }
        root.addView(scene, FrameLayout.LayoutParams(-1, -1))

        // Drawn above the 3D scene without consuming touch, so model gestures remain usable.
        root.addView(HolographicProjectionHud(context), FrameLayout.LayoutParams(-1, -1))

        val top = TextView(context).apply {
            text = "◈  ATLAS  /  HOLOGRAPHIC PROJECTION"
            textSize = 10f
            letterSpacing = 0.15f
            setTextColor(Color.rgb(104, 244, 255))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(15), dp(12), dp(15), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.argb(165, 0, 13, 29))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.argb(175, 30, 218, 255))
            }
        }
        root.addView(top, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(12)
        })

        val bottom = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(15), dp(10), dp(15), dp(11))
            background = GradientDrawable().apply {
                setColor(Color.argb(190, 0, 12, 28))
                cornerRadius = dp(15).toFloat()
                setStroke(dp(1), Color.argb(150, 22, 204, 245))
            }
            addView(TextView(context).apply {
                text = title.uppercase()
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = "TOUCH • DRAG TO ROTATE • PINCH TO ZOOM"
                textSize = 9f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(103, 229, 255))
                setPadding(0, dp(4), 0, 0)
            })
        }
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(16), 0, dp(16), dp(14))
        })

        val status = TextView(context).apply {
            tag = "atlas_model_status"
            text = "INITIALIZING PROJECTION..."
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(104, 232, 255))
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.argb(185, 0, 14, 30))
                cornerRadius = dp(9).toFloat()
                setStroke(dp(1), Color.argb(100, 25, 198, 235))
            }
        }
        root.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(66)
            marginEnd = dp(12)
        })

        val safeUrl = modelUrl.takeIf { it.startsWith("https://") } ?: DEFAULT_MODEL_URL
        try {
            scene.modelLoader.loadModelInstanceAsync(safeUrl) { instance ->
                try {
                    if (instance != null) {
                        val modelNode = ModelNode(
                            modelInstance = instance,
                            // Keep animation off by default to reduce phone rendering load.
                            autoAnimate = false,
                            scaleToUnits = 1.0f
                        ).apply {
                            isEditable = true
                            isTouchable = true
                        }
                        scene.addChildNode(modelNode)
                        activeModelNode = modelNode
                        originalScale = modelNode.scale
                        zoomFactor = 1f
                        status.text = "●  3D PROJECTION ONLINE"
                        status.setTextColor(Color.rgb(90, 255, 195))
                    } else {
                        status.text = "MODEL COULD NOT LOAD"
                        status.setTextColor(Color.rgb(255, 170, 120))
                    }
                } catch (error: Exception) {
                    status.text = "3D MODEL COULD NOT BE DISPLAYED"
                    status.setTextColor(Color.rgb(255, 170, 120))
                }
            }
        } catch (error: Exception) {
            status.text = "3D MODEL LOADING FAILED"
            status.setTextColor(Color.rgb(255, 170, 120))
        }
        return root
    }

    private fun projectionErrorView(message: String): View {
        return TextView(context).apply {
            text = "ATLAS  /  3D PROJECTION\\n\\n$message\\n\\nThe rest of ATLAS is still available. Close this display and try another visual."
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(150, 230, 235))
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
    }

    /**
     * Animated HUD: soft volumetric aura, orbital projection rings, a light
     * emitter beneath the model, drifting particles and a moving scan band.
     * The transparent overlay deliberately does not intercept SceneView gestures.
     */
    private inner class HolographicProjectionHud(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val startTime = System.currentTimeMillis()

        init {
            isClickable = false
            isFocusable = false
            // Avoid allocating a separate hardware layer above the Filament surface.
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            post(invalidateFrame)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(invalidateFrame)
            super.onDetachedFromWindow()
        }

        private val invalidateFrame = object : Runnable {
            override fun run() {
                if (isAttachedToWindow) {
                    invalidate()
                    postDelayed(this, 100L)
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val t = (System.currentTimeMillis() - startTime) / 1000f
            val cx = w * 0.5f
            val cy = h * 0.53f
            val minSide = minOf(w, h)

            // Diffused cyan aura behind the projected object.
            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx, cy, minSide * 0.48f,
                intArrayOf(Color.argb(34, 25, 218, 255), Color.argb(13, 0, 150, 220), Color.TRANSPARENT),
                floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, minSide * 0.48f, paint)
            paint.shader = null

            // Fine perspective-like horizontal scan grid, kept subtle over the model.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(0.7f).toFloat()
            paint.color = Color.argb(25, 65, 220, 255)
            var gy = dp(26).toFloat()
            while (gy < h - dp(24)) {
                canvas.drawLine(dp(12).toFloat(), gy, w - dp(12), gy, paint)
                gy += dp(17)
            }

            // Soft vertical projection shaft, rising from the emitter platform.
            paint.style = Paint.Style.FILL
            paint.shader = android.graphics.LinearGradient(
                cx, h * 0.78f, cx, h * 0.30f,
                intArrayOf(Color.argb(0, 35, 224, 255), Color.argb(23, 35, 224, 255), Color.argb(0, 35, 224, 255)),
                null, Shader.TileMode.CLAMP
            )
            val beam = android.graphics.Path().apply {
                moveTo(cx - minSide * 0.20f, h * 0.76f)
                lineTo(cx + minSide * 0.20f, h * 0.76f)
                lineTo(cx + minSide * 0.075f, h * 0.31f)
                lineTo(cx - minSide * 0.075f, h * 0.31f)
                close()
            }
            canvas.drawPath(beam, paint)
            paint.shader = null

            // Three animated elliptical rings create the hologram projector base.
            val ringY = h * 0.755f
            val ringW = minSide * 0.34f
            val ringH = minSide * 0.075f
            for (i in 0..2) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(if (i == 1) 1.7f else 1f).toFloat()
                paint.color = Color.argb(if (i == 1) 145 else 85, 58, 226, 255)
                val pulse = 1f + 0.035f * sin(t * 1.8f + i)
                val oval = android.graphics.RectF(
                    cx - ringW * pulse * (1f - i * 0.13f),
                    ringY - ringH * pulse * (1f - i * 0.12f),
                    cx + ringW * pulse * (1f - i * 0.13f),
                    ringY + ringH * pulse * (1f - i * 0.12f)
                )
                canvas.drawOval(oval, paint)
                canvas.save()
                canvas.rotate(t * (if (i == 1) -24f else 17f) + i * 70f, cx, ringY)
                paint.strokeWidth = dp(2).toFloat()
                canvas.drawArc(oval, 12f, 62f + i * 10f, false, paint)
                canvas.drawArc(oval, 190f, 38f, false, paint)
                canvas.restore()
            }

            // Light nodes orbit the platform to suggest active projection emitters.
            paint.style = Paint.Style.FILL
            for (i in 0 until 12) {
                val angle = (i * 30f + t * 28f) * Math.PI.toFloat() / 180f
                val px = cx + cos(angle) * ringW * 0.82f
                val py = ringY + sin(angle) * ringH * 0.82f
                paint.color = Color.argb(150, 90, 242, 255)
                canvas.drawCircle(px, py, dp(if (i % 3 == 0) 2 else 1).toFloat(), paint)
            }

            // Moving scan band and small floating energy particles.
            val scanY = h * (0.28f + ((t * 0.19f) % 0.48f))
            paint.style = Paint.Style.FILL
            paint.shader = android.graphics.LinearGradient(
                0f, scanY - dp(13), 0f, scanY + dp(13),
                intArrayOf(Color.TRANSPARENT, Color.argb(30, 65, 225, 255), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawRect(dp(10).toFloat(), scanY - dp(13), w - dp(10), scanY + dp(13), paint)
            paint.shader = null
            for (i in 0 until 22) {
                val phase = t * (0.18f + (i % 5) * 0.035f) + i * 1.71f
                val px = cx + sin(phase) * minSide * (0.12f + (i % 4) * 0.045f)
                val py = h * 0.48f + cos(phase * 0.83f) * minSide * 0.25f
                paint.color = Color.argb((45 + 55 * (0.5f + 0.5f * sin(phase))).toInt(), 90, 230, 255)
                canvas.drawCircle(px, py, dp(if (i % 5 == 0) 2 else 1).toFloat(), paint)
            }

            // Four precise corner brackets frame the projection field.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1.5f).toFloat()
            paint.color = Color.argb(155, 54, 220, 255)
            val m = dp(13).toFloat()
            val c = dp(27).toFloat()
            canvas.drawLine(m, m, m + c, m, paint)
            canvas.drawLine(m, m, m, m + c, paint)
            canvas.drawLine(w - m, m, w - m - c, m, paint)
            canvas.drawLine(w - m, m, w - m, m + c, paint)
            canvas.drawLine(m, h - m, m + c, h - m, paint)
            canvas.drawLine(m, h - m, m, h - m - c, paint)
            canvas.drawLine(w - m, h - m, w - m - c, h - m, paint)
            canvas.drawLine(w - m, h - m, w - m, h - m - c, paint)

            // Tiny center reticle, positioned above the base.
            paint.strokeWidth = dp(1).toFloat()
            paint.color = Color.argb(105, 88, 235, 255)
            canvas.drawCircle(cx, cy, dp(13).toFloat(), paint)
            canvas.drawLine(cx - dp(19), cy, cx - dp(9), cy, paint)
            canvas.drawLine(cx + dp(9), cy, cx + dp(19), cy, paint)
            canvas.drawLine(cx, cy - dp(19), cx, cy - dp(9), paint)
            canvas.drawLine(cx, cy + dp(9), cx, cy + dp(19), paint)

            if (handlerAttached) postInvalidateOnAnimation()
        }

        private val handlerAttached: Boolean
            get() = isAttachedToWindow
    }

    companion object {
        // Khronos glTF Sample Assets ToyCar model (GLB).
        private const val DEFAULT_MODEL_URL =
            "https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/main/Models/ToyCar/glTF-Binary/ToyCar.glb"
    }
}
