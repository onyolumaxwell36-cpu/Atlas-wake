package com.atlas.wake

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.BitmapFactory
import android.app.AlertDialog
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Native interactive renderer for ATLAS learning, research, planning and technical visuals. */
class AtlasVisualRenderer(
    private val context: Context,
    private val onAction: (String) -> Unit,
    private val on3DViewerReady: (Atlas3DViewer) -> Unit = {}
) {
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private val surface = Color.rgb(5, 34, 26)
    private val accent = Color.rgb(0, 235, 135)
    private val muted = Color.rgb(160, 190, 178)

    fun createView(payload: JSONObject, expanded: Boolean = false): View {
        val scroll = ScrollView(context).apply { isFillViewport = true; setPadding(dp(3), dp(4), dp(3), dp(8)) }
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(5), dp(5), dp(5), dp(10)) }
        scroll.addView(root)
        val type = payload.optString("type", "cards").lowercase()
        root.addView(text("ATLAS  /  ${type.uppercase()}", 9f, accent, true))
        root.addView(text(safe(payload.optString("title"), "ATLAS TASK RESULTS", 90), if (expanded) 22f else 18f, Color.WHITE, true).apply { setPadding(0, dp(4), 0, dp(3)) })
        val subtitle = safe(payload.optString("subtitle"), "", 180)
        if (subtitle.isNotBlank()) root.addView(text(subtitle, 11f, muted, false).apply { setPadding(0, 0, 0, dp(9)) })
        when (type) {
            "matrix" -> matrix(root, payload)
            "table" -> table(root, payload)
            "chart" -> chart(root, payload)
            "diagram" -> diagram(root, payload)
            "imagegallery" -> imageGallery(root, payload, expanded)
            "model3d" -> {
                val viewer = Atlas3DViewer(context)
                on3DViewerReady(viewer)
                root.addView(viewer.createView(
                    safe(payload.optString("title"), "3D MODEL", 90),
                    safe(payload.optString("modelUrl"), "", 1200)
                ), LinearLayout.LayoutParams(-1, dp(if (expanded) 680 else 420)))
            }
            else -> items(root, payload, type, expanded)
        }
        val actions = payload.optJSONArray("actions")
        if (actions != null && actions.length() > 0) {
            root.addView(text("EXPLORE FURTHER", 9f, accent, true).apply { setPadding(0, dp(12), 0, dp(5)) })
            for (i in 0 until minOf(actions.length(), 4)) {
                val action = actions.optJSONObject(i) ?: continue
                val prompt = safe(action.optString("prompt"), "", 240)
                if (prompt.isNotBlank()) root.addView(button(safe(action.optString("label"), "Explore", 48)) { onAction(prompt) })
            }
        }
        return scroll
    }


    /** Presents retrieved reference images in an ATLAS holographic-style projection frame. */
    private fun imageGallery(root: LinearLayout, payload: JSONObject, expanded: Boolean) {
        val images = payload.optJSONArray("images") ?: JSONArray()
        if (images.length() == 0) {
            root.addView(text("No reference images were found for this subject.", 12f, muted, false))
            return
        }
        root.addView(text("HOLOGRAPHIC VISUAL PROJECTION", 10f, Color.rgb(73, 238, 255), true).apply {
            setPadding(0, dp(5), 0, dp(9))
        })
        for (index in 0 until minOf(images.length(), if (expanded) 6 else 3)) {
            val item = images.optJSONObject(index) ?: continue
            val title = safe(item.optString("title"), "Reference image " + (index + 1), 110)
            val description = safe(item.optString("description"), "", 260)
            val imageUrl = safe(item.optString("image"), "", 1200)
            val sourceUrl = safe(item.optString("source"), "", 1200)
            val license = safe(item.optString("license"), "See source page", 80)
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.rgb(3, 20, 38), Color.rgb(2, 43, 57), Color.rgb(3, 17, 34))).apply {
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.rgb(0, 205, 235))
                }
                elevation = dp(5).toFloat()
            }
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(text("◈  ATLAS HOLO-FEED", 9f, Color.rgb(67, 238, 255), true),
                LinearLayout.LayoutParams(0, -2, 1f))
            header.addView(text("PROJECTION 0" + (index + 1), 8f, Color.rgb(123, 194, 220), true))
            card.addView(header)
            card.addView(text(title, 14f, Color.WHITE, true).apply {
                setPadding(dp(2), dp(8), dp(2), dp(8))
            })
            val stage = FrameLayout(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.rgb(0, 13, 28), Color.rgb(0, 38, 54), Color.rgb(0, 10, 24))).apply {
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), Color.rgb(0, 185, 220))
                }
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            val picture = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                minimumHeight = dp(if (expanded) 230 else 185)
                setBackgroundColor(Color.rgb(0, 10, 22))
                contentDescription = title
            }
            stage.addView(picture, FrameLayout.LayoutParams(-1, -1))
            stage.addView(HologramOverlay(context), FrameLayout.LayoutParams(-1, -1))
            card.addView(stage, LinearLayout.LayoutParams(-1, dp(if (expanded) 290 else 225)))
            card.addView(text("LIVE REFERENCE  •  HOLOGRAPHIC DISPLAY", 8f,
                Color.rgb(65, 224, 255), true).apply {
                setPadding(dp(2), dp(7), dp(2), dp(2))
            })
            if (description.isNotBlank()) card.addView(text(description, 10f,
                Color.rgb(185, 213, 226), false).apply {
                setPadding(dp(2), dp(5), dp(2), dp(3))
            })
            card.addView(text("Source: Wikimedia Commons  •  Licence: " + license, 9f,
                Color.rgb(85, 213, 232), false).apply {
                setPadding(dp(2), dp(5), dp(2), dp(2))
            })
            if (sourceUrl.startsWith("https://")) card.setOnClickListener {
                try {
                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(sourceUrl))
                    context.startActivity(intent)
                } catch (_: Exception) { }
            }
            root.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(13) })
            if (imageUrl.startsWith("https://")) {
                thread {
                    var connection: HttpURLConnection? = null
                    val bitmap = try {
                        connection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 12000
                            readTimeout = 18000
                            instanceFollowRedirects = true
                        }
                        connection.inputStream.use { BitmapFactory.decodeStream(it) }
                    } catch (_: Exception) {
                        null
                    } finally {
                        connection?.disconnect()
                    }
                    picture.post {
                        if (bitmap != null) {
                            picture.setImageBitmap(bitmap)
                            picture.setOnClickListener {
                                val enlarged = ImageView(context).apply {
                                    setImageBitmap(bitmap)
                                    scaleType = ImageView.ScaleType.FIT_CENTER
                                    adjustViewBounds = true
                                    setBackgroundColor(Color.rgb(0, 10, 22))
                                    setPadding(dp(8), dp(8), dp(8), dp(8))
                                }
                                AlertDialog.Builder(context)
                                    .setTitle("ATLAS HOLOGRAPHIC INSPECTION")
                                    .setView(enlarged)
                                    .setPositiveButton("Close", null)
                                    .show()
                            }
                        } else {
                            picture.setImageDrawable(null)
                            picture.contentDescription = "Image could not be loaded: " + title
                        }
                    }
                }
            }
        }
    }

    /** Draws a cyan projection grid, scan lines and HUD corner markers over each image. */
    private inner class HologramOverlay(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1).toFloat()
            paint.color = Color.argb(42, 67, 229, 255)
            val gap = dp(12).toFloat()
            var y = gap
            while (y < h) {
                canvas.drawLine(0f, y, w, y, paint)
                y += gap
            }
            paint.color = Color.argb(95, 65, 232, 255)
            paint.strokeWidth = dp(2).toFloat()
            val corner = dp(17).toFloat()
            val inset = dp(7).toFloat()
            canvas.drawLine(inset, inset, inset + corner, inset, paint)
            canvas.drawLine(inset, inset, inset, inset + corner, paint)
            canvas.drawLine(w - inset, inset, w - inset - corner, inset, paint)
            canvas.drawLine(w - inset, inset, w - inset, inset + corner, paint)
            canvas.drawLine(inset, h - inset, inset + corner, h - inset, paint)
            canvas.drawLine(inset, h - inset, inset, h - inset - corner, paint)
            canvas.drawLine(w - inset, h - inset, w - inset - corner, h - inset, paint)
            canvas.drawLine(w - inset, h - inset, w - inset, h - inset - corner, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(190, 3, 24, 42)
            canvas.drawRoundRect(dp(12).toFloat(), h - dp(27).toFloat(),
                dp(112).toFloat(), h - dp(9).toFloat(), dp(5).toFloat(), dp(5).toFloat(), paint)
            paint.color = Color.rgb(80, 235, 255)
            paint.textSize = dp(8).toFloat()
            paint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            canvas.drawText("ATLAS  •  HOLO", dp(18).toFloat(), h - dp(15).toFloat(), paint)
            paint.color = Color.argb(150, 80, 235, 255)
            canvas.drawCircle(w - dp(16).toFloat(), dp(16).toFloat(), dp(3).toFloat(), paint)
        }
    }

    private fun items(root: LinearLayout, payload: JSONObject, type: String, expanded: Boolean) {
        val arr = payload.optJSONArray("items") ?: JSONArray()
        for (i in 0 until minOf(arr.length(), if (expanded) 14 else 7)) {
            val item = arr.optJSONObject(i) ?: continue
            val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10)); background = rounded(surface, Color.rgb(0,100,66), 14) }
            val title = safe(item.optString("title"), "Item ${i+1}", 90)
            if (type == "checklist") {
                val check = CheckBox(context).apply { text = title; textSize = 13f; setTextColor(Color.WHITE); buttonTintList = android.content.res.ColorStateList.valueOf(accent); isChecked = item.optBoolean("checked", false) }
                card.addView(check)
                check.setOnCheckedChangeListener { _, checked -> check.alpha = if (checked) .65f else 1f }
            } else {
                card.addView(text((if (type == "steps" || type == "timeline") "${i+1}. " else "◆  ") + title, 13f, Color.WHITE, true))
            }
            val value = safe(item.optString("value"), "", 80)
            if (value.isNotBlank()) card.addView(text(value, if (type == "metrics") 23f else 14f, accent, true).apply { setPadding(0, dp(5), 0, 0) })
            val desc = safe(item.optString("description"), "", 240)
            if (desc.isNotBlank()) card.addView(text(desc, 11f, muted, false).apply { setPadding(0, dp(4), 0, 0) })
            root.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        }
    }

    private fun matrix(root: LinearLayout, payload: JSONObject) {
        val rows = payload.optJSONArray("rows") ?: JSONArray()
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(7), dp(7), dp(7), dp(7)); background = rounded(surface, accent, 12) }
        val cells = mutableListOf<TextView>()
        var selected = -1
        for (r in 0 until minOf(rows.length(), 12)) {
            val row = rows.optJSONArray(r) ?: continue
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until minOf(row.length(), 12)) {
                val index = r * 12 + c
                val cell = text(row.optString(c).take(18), 12f, Color.WHITE, true).apply {
                    gravity = Gravity.CENTER; setPadding(dp(4), dp(10), dp(4), dp(10)); background = rounded(Color.rgb(3,20,16), Color.rgb(0,110,75), 6)
                    setOnClickListener {
                        selected = index
                        cells.forEachIndexed { idx, v -> v.background = rounded(if (idx == selected) Color.rgb(0,85,56) else Color.rgb(3,20,16), if (idx == selected) accent else Color.rgb(0,110,75), 6) }
                    }
                }
                cells.add(cell)
                line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
            }
            box.addView(line)
        }
        root.addView(box)
        root.addView(text("Tap a cell to highlight it.", 10f, muted, false))
    }

    private fun table(root: LinearLayout, payload: JSONObject) {
        val headers = payload.optJSONArray("headers") ?: JSONArray()
        val rows = payload.optJSONArray("rows") ?: JSONArray()
        val horizontal = HorizontalScrollView(context)
        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(5), dp(5), dp(5), dp(5)); background = rounded(surface, accent, 10) }
        fun row(values: JSONArray, heading: Boolean) {
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until minOf(values.length(), 8)) {
                line.addView(text(values.optString(i).take(70), 10f, if (heading) accent else Color.WHITE, heading).apply { setPadding(dp(7), dp(8), dp(7), dp(8)) }, LinearLayout.LayoutParams(dp(112), -2))
            }
            grid.addView(line)
        }
        row(headers, true)
        for (i in 0 until minOf(rows.length(), 18)) rows.optJSONArray(i)?.let { row(it, false) }
        horizontal.addView(grid); root.addView(horizontal)
        root.addView(text("Swipe sideways to inspect all columns.", 10f, muted, false))
    }

    private fun chart(root: LinearLayout, payload: JSONObject) {
        val labels = payload.optJSONArray("labels") ?: JSONArray()
        val values = payload.optJSONArray("values") ?: JSONArray()
        if (labels.length() == 0 || values.length() == 0) { root.addView(text("Chart data is unavailable.", 12f, muted, false)); return }
        root.addView(InteractiveChart(context, labels, values), LinearLayout.LayoutParams(-1, dp(210)))
        root.addView(text("Tap a bar to reveal its value.", 10f, muted, false))
    }

    private fun diagram(root: LinearLayout, payload: JSONObject) {
        val nodes = payload.optJSONArray("nodes") ?: JSONArray()
        if (nodes.length() == 0) {
            root.addView(text("No diagram elements were supplied.", 12f, muted, false))
            return
        }
        val detail = text("TAP A DIAGRAM NODE TO INSPECT IT", 11f, accent, true).apply {
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        val diagram = DiagramCanvas(context, nodes) { label, description ->
            detail.text = if (description.isBlank()) label else "$label — $description"
        }
        root.addView(diagram, LinearLayout.LayoutParams(-1, dp(104) * minOf(nodes.length(), 8) + dp(20)))
        root.addView(detail)
    }

    /** Draws a real connected flow diagram rather than presenting diagram nodes as a text list. */
    private inner class DiagramCanvas(
        ctx: Context,
        private val nodes: JSONArray,
        private val onSelect: (String, String) -> Unit
    ) : View(ctx) {
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dp(13).toFloat()
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            strokeWidth = dp(2).toFloat()
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private var selected = 0
        private val count = minOf(nodes.length(), 8)
        private val boxRects = mutableListOf<android.graphics.RectF>()

        init {
            isClickable = true
            isFocusable = true
            for (i in 0 until count) {
                val node = nodes.optJSONObject(i) ?: JSONObject()
                if (i == 0) onSelect(safe(node.optString("label"), "Concept 1", 70),
                    safe(node.optString("description"), "", 180))
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            boxRects.clear()
            val left = dp(16).toFloat()
            val right = width - dp(16).toFloat()
            val boxHeight = dp(62).toFloat()
            val gap = dp(40).toFloat()
            val total = count * boxHeight + max(0, count - 1) * gap
            val start = max(dp(8).toFloat(), (height - total) / 2f)
            val centerX = width / 2f

            for (i in 0 until count) {
                val top = start + i * (boxHeight + gap)
                val rect = android.graphics.RectF(left, top, right, top + boxHeight)
                boxRects.add(rect)

                if (i > 0) {
                    val previousBottom = top - gap
                    val arrowStart = previousBottom + dp(3)
                    val arrowEnd = top - dp(5)
                    canvas.drawLine(centerX, arrowStart, centerX, arrowEnd, arrowPaint)
                    canvas.drawLine(centerX, arrowEnd, centerX - dp(5), arrowEnd - dp(6), arrowPaint)
                    canvas.drawLine(centerX, arrowEnd, centerX + dp(5), arrowEnd - dp(6), arrowPaint)
                }

                boxPaint.style = Paint.Style.FILL
                boxPaint.color = if (i == selected) Color.rgb(0, 88, 58) else surface
                canvas.drawRoundRect(rect, dp(13).toFloat(), dp(13).toFloat(), boxPaint)
                boxPaint.style = Paint.Style.STROKE
                boxPaint.strokeWidth = if (i == selected) dp(2).toFloat() else dp(1).toFloat()
                boxPaint.color = if (i == selected) Color.WHITE else accent
                canvas.drawRoundRect(rect, dp(13).toFloat(), dp(13).toFloat(), boxPaint)

                val node = nodes.optJSONObject(i) ?: JSONObject()
                val label = safe(node.optString("label"), "Concept ${i + 1}", 70)
                val display = if (label.length > 28) label.take(25) + "…" else label
                textPaint.color = Color.WHITE
                canvas.drawText(display, centerX, top + boxHeight / 2f + dp(5), textPaint)
                textPaint.color = accent
                textPaint.textSize = dp(8).toFloat()
                canvas.drawText("STEP ${i + 1}", centerX, top + dp(13).toFloat(), textPaint)
                textPaint.textSize = dp(13).toFloat()
            }
        }

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.action == android.view.MotionEvent.ACTION_UP) {
                val index = boxRects.indexOfFirst { it.contains(event.x, event.y) }
                if (index >= 0) {
                    selected = index
                    val node = nodes.optJSONObject(index) ?: JSONObject()
                    onSelect(safe(node.optString("label"), "Concept ${index + 1}", 70),
                        safe(node.optString("description"), "", 180))
                    invalidate()
                    performClick()
                }
                return true
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    private fun button(label: String, click: () -> Unit) = Button(context).apply {
        text = label; textSize = 11f; isAllCaps = false; setTextColor(Color.WHITE); background = rounded(surface, accent, 12); setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(4); bottomMargin = dp(3) }
    }
    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color); if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private fun rounded(fill: Int, stroke: Int, radius: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(radius).toFloat(); setStroke(dp(1), stroke) }
    private fun safe(value: String?, fallback: String, limit: Int) = value.orEmpty().trim().take(limit).ifBlank { fallback }

    private inner class InteractiveChart(ctx: Context, private val labels: JSONArray, private val values: JSONArray) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var selected = -1
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val n = minOf(labels.length(), values.length(), 10)
            if (n == 0) return
            val left = dp(24).toFloat(); val bottom = height - dp(34).toFloat(); val top = dp(16).toFloat()
            val nums = (0 until n).map { values.optDouble(it, 0.0).toFloat() }
            val maximum = max(1f, nums.maxOrNull() ?: 1f)
            val slot = (width - left - dp(12)) / n
            paint.color = Color.rgb(75,115,98); canvas.drawLine(left, bottom, width-dp(8).toFloat(), bottom, paint)
            for (i in 0 until n) {
                val x = left + i * slot + slot * .2f
                val h = (bottom-top) * nums[i].coerceAtLeast(0f) / maximum
                paint.color = if (i == selected) Color.WHITE else accent
                canvas.drawRoundRect(x, bottom-h, x+slot*.55f, bottom, dp(5).toFloat(), dp(5).toFloat(), paint)
                paint.color = muted; paint.textSize = dp(9).toFloat(); canvas.drawText(labels.optString(i).take(9), x-dp(3), height-dp(10).toFloat(), paint)
                if (i == selected) { paint.color = Color.WHITE; paint.textSize = dp(10).toFloat(); canvas.drawText(nums[i].toString(), x, max(top,bottom-h-dp(5)), paint) }
            }
        }
        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.action == android.view.MotionEvent.ACTION_UP) {
                val n = minOf(labels.length(), values.length(), 10)
                if (n == 0) return false
                val slot = (width-dp(36)).toFloat()/n
                selected = (((event.x-dp(24))/slot).toInt()).coerceIn(0,n-1)
                invalidate(); performClick(); return true
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
    }
}
