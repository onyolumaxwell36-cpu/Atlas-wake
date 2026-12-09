package com.atlas.wake

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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

/**
 * Native Filament 3D model viewer for ATLAS.
 * SceneView supplies real perspective geometry and orbit/pinch camera gestures;
 * the overlay supplies the holographic HUD styling.
 */
class Atlas3DViewer(private val context: Context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    fun createView(title: String, modelUrl: String): View {
        val root = FrameLayout(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(1, 8, 22), Color.rgb(0, 28, 43), Color.rgb(1, 5, 18))
            )
        }

        val scene = SceneView(context, isOpaque = false).apply {
            setZOrderMediaOverlay(true)
            (context as? ComponentActivity)?.let { lifecycle = it.lifecycle }
                ?: (context as? LifecycleOwner)?.let { lifecycle = it.lifecycle }
        }
        root.addView(scene, FrameLayout.LayoutParams(-1, -1))

        val hud = ProjectionHud(context)
        root.addView(hud, FrameLayout.LayoutParams(-1, -1))

        val top = TextView(context).apply {
            text = "◈  ATLAS  /  LIVE 3D PROJECTION"
            textSize = 10f
            letterSpacing = 0.12f
            setTextColor(Color.rgb(78, 238, 255))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(14), dp(12), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.argb(190, 2, 18, 32))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.argb(150, 0, 205, 235))
            }
        }
        root.addView(top, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(12)
        })

        val bottom = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(9), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.argb(205, 2, 17, 31))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.argb(130, 0, 190, 225))
            }
            addView(TextView(context).apply {
                text = title.uppercase()
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            addView(TextView(context).apply {
                text = "DRAG TO ROTATE  •  PINCH TO ZOOM"
                textSize = 9f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(83, 225, 245))
                setPadding(0, dp(4), 0, 0)
            })
        }
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(16), 0, dp(16), dp(14))
        })

        val safeUrl = modelUrl.takeIf { it.startsWith("https://") }
            ?: DEFAULT_MODEL_URL
        scene.modelLoader.loadModelInstanceAsync(safeUrl) { instance ->
            if (instance != null && !scene.isDestroyed) {
                scene.addChildNode(ModelNode(
                    modelInstance = instance,
                    autoAnimate = true,
                    scaleToUnits = 1.0f
                ))
                root.findViewWithTag<TextView>("atlas_model_status")?.apply {
                    text = "3D MODEL ONLINE"
                    setTextColor(Color.rgb(78, 255, 190))
                }
            } else if (!scene.isDestroyed) {
                root.findViewWithTag<TextView>("atlas_model_status")?.text =
                    "MODEL COULD NOT LOAD • CHECK CONNECTION"
            }
        }

        val status = TextView(context).apply {
            tag = "atlas_model_status"
            text = "LOADING 3D GEOMETRY..."
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(80, 225, 245))
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.argb(185, 2, 18, 32))
                cornerRadius = dp(8).toFloat()
            }
        }
        root.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(62)
            marginEnd = dp(12)
        })
        return root
    }

    private inner class ProjectionHud(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1).toFloat()
            paint.color = Color.argb(45, 50, 225, 255)
            var y = dp(22).toFloat()
            while (y < h - dp(22)) {
                canvas.drawLine(dp(12).toFloat(), y, w - dp(12), y, paint)
                y += dp(18)
            }
            paint.color = Color.argb(170, 40, 225, 255)
            paint.strokeWidth = dp(2).toFloat()
            val c = dp(24).toFloat()
            val m = dp(12).toFloat()
            canvas.drawLine(m, m, m + c, m, paint)
            canvas.drawLine(m, m, m, m + c, paint)
            canvas.drawLine(w - m, m, w - m - c, m, paint)
            canvas.drawLine(w - m, m, w - m, m + c, paint)
            canvas.drawLine(m, h - m, m + c, h - m, paint)
            canvas.drawLine(m, h - m, m, h - m - c, paint)
            canvas.drawLine(w - m, h - m, w - m - c, h - m, paint)
            canvas.drawLine(w - m, h - m, w - m, h - m - c, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(150, 55, 225, 255)
            canvas.drawCircle(w / 2f, h / 2f, dp(2).toFloat(), paint)
        }
    }

    companion object {
        // Khronos glTF Sample Assets ToyCar model (GLB).
        private const val DEFAULT_MODEL_URL =
            "https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/main/Models/ToyCar/glTF-Binary/ToyCar.glb"
    }
}
