package com.atlas.wake

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/**
 * Renders safe, bounded visual payloads returned by the ATLAS task engine.
 * The same renderer is used inline and inside the expanded workspace.
 */
class AtlasVisualRenderer(
    private val context: Context,
    private val onAction: (String) -> Unit
) {
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()

    private val background = Color.rgb(3, 20, 16)
    private val surface = Color.rgb(5, 34, 26)
    private val accent = Color.rgb(0, 235, 135)
    private val muted = Color.rgb(160, 190, 178)

    fun createView(payload: JSONObject, expanded: Boolean = false): View {
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(2), dp(4), dp(2), dp(8))
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        scroll.addView(content)

        val title = safeText(payload.optString("title"), "ATLAS TASK RESULTS", 90)
        val subtitle = safeText(payload.optString("subtitle"), "", 180)
        val type = payload.optString("type", "cards").lowercase()
        val items = payload.optJSONArray("items")
        val maxItems = if (expanded) 10 else 6

        val eyebrow = text("ATLAS  /  ${type.replaceFirstChar { it.uppercase() }}", 9f, accent, true)
        eyebrow.letterSpacing = 0.12f
        content.addView(eyebrow)

        val heading = text(title, if (expanded) 21f else 17f, Color.WHITE, true)
        heading.setPadding(0, dp(3), 0, dp(2))
        content.addView(heading)

        if (subtitle.isNotBlank()) {
            val supporting = text(subtitle, 11f, muted, false)
            supporting.setPadding(0, 0, 0, dp(8))
            content.addView(supporting)
        }

        if (items == null || items.length() == 0) {
            content.addView(text("There are no visual items to display yet.", 12f, muted, false))
            return scroll
        }

        val count = minOf(items.length(), maxItems)
        for (index in 0 until count) {
            val item = items.optJSONObject(index) ?: continue
            content.addView(createItem(item, index, type))
        }

        val actions = payload.optJSONArray("actions")
        if (actions != null && actions.length() > 0) {
            val actionHeading = text("NEXT ACTIONS", 9f, accent, true)
            actionHeading.setPadding(0, dp(8), 0, dp(5))
            content.addView(actionHeading)
            for (index in 0 until minOf(actions.length(), 3)) {
                val action = actions.optJSONObject(index) ?: continue
                val label = safeText(action.optString("label"), "Continue", 48)
                val prompt = safeText(action.optString("prompt"), "", 240)
                if (prompt.isBlank()) continue
                val button = Button(context).apply {
                    text = label
                    textSize = 11f
                    isAllCaps = false
                    setTextColor(Color.WHITE)
                    background = rounded(surface, accent, 12)
                    setOnClickListener { onAction(prompt) }
                }
                content.addView(button, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(44)
                ).apply { topMargin = dp(4) })
            }
        }
        return scroll
    }

    private fun createItem(item: JSONObject, index: Int, type: String): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(surface, Color.rgb(0, 100, 66), 14)
        }
        val title = safeText(item.optString("title"), "Item ${index + 1}", 90)
        val description = safeText(item.optString("description"), "", 220)
        val value = safeText(item.optString("value"), "", 60)
        val status = safeText(item.optString("status"), "", 40)

        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val marker = when (type) {
            "steps", "timeline" -> "${index + 1}."
            "checklist" -> "✓"
            else -> "◆"
        }
        val markerView = text(marker, 13f, accent, true)
        markerView.setPadding(0, 0, dp(9), 0)
        top.addView(markerView)
        val titleView = text(title, 13f, Color.WHITE, true)
        top.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        if (status.isNotBlank()) {
            val statusView = text(status, 9f, accent, true)
            top.addView(statusView)
        }
        card.addView(top)

        if (value.isNotBlank()) {
            val valueView = text(value, if (type == "metrics") 22f else 14f, accent, true)
            valueView.setPadding(0, dp(5), 0, 0)
            card.addView(valueView)
        }
        if (description.isNotBlank()) {
            val descriptionView = text(description, 11f, muted, false)
            descriptionView.setPadding(0, dp(4), 0, 0)
            card.addView(descriptionView)
        }
        return card.apply {
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            params.bottomMargin = dp(7)
            layoutParams = params
        }
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }

    private fun rounded(fill: Int, stroke: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), stroke)
    }

    private fun safeText(value: String?, fallback: String, maxLength: Int): String =
        value.orEmpty().trim().take(maxLength).ifBlank { fallback }
}
