package com.atlas.wake

import android.app.AlertDialog
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Visual sample product catalogue. Images are fetched from the URLs supplied
 * by the catalogue API; the details view supports browsing multiple angles.
 */
class AtlasProductShowcase(private val context: Context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(n: Int) = (n * density).toInt()
    private val ink = Color.rgb(7, 20, 17)
    private val panel = Color.rgb(13, 39, 31)
    private val accent = Color.rgb(0, 225, 135)
    private val muted = Color.rgb(170, 193, 183)

    fun createView(products: JSONArray): View {
        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(18))
        }
        scroll.addView(root)
        root.addView(label("ATLAS  /  VISUAL CATALOGUE", 10f, accent, true))
        root.addView(label("Explore the shoes", 22f, Color.WHITE, true).apply {
            setPadding(0, dp(4), 0, dp(3))
        })
        root.addView(label("Sample collection • Tap a product to inspect its images", 12f, muted, false))
        root.addView(label("SAMPLE ITEMS — NOT LIVE SELLER LISTINGS", 9f, accent, true).apply {
            setPadding(0, dp(8), 0, dp(10))
        })

        for (i in 0 until products.length()) {
            val product = products.optJSONObject(i) ?: continue
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(9), dp(9), dp(9), dp(9))
                background = rounded(panel, Color.rgb(0, 105, 70), 14)
                isClickable = true
                isFocusable = true
            }
            val photo = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(Color.DKGRAY, Color.TRANSPARENT, 10)
            }
            card.addView(photo, LinearLayout.LayoutParams(dp(112), dp(112)))
            val details = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            details.addView(label(product.optString("name"), 15f, Color.WHITE, true))
            details.addView(label(product.optString("category", "Sample product"), 10f, accent, true).apply {
                setPadding(0, dp(4), 0, dp(5))
            })
            details.addView(label(product.optString("description"), 11f, muted, false))
            details.addView(label("TAP TO INSPECT  ›", 10f, accent, true).apply {
                setPadding(0, dp(8), 0, 0)
            })
            card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            card.setOnClickListener { showDetails(product) }
            root.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(9)
            })
            loadImage(product.optString("image")) { bitmap ->
                if (bitmap != null) photo.setImageBitmap(bitmap)
            }
        }
        return scroll
    }

    private fun showDetails(product: JSONObject) {
        val gallery = product.optJSONArray("gallery") ?: JSONArray()
        val urls = mutableListOf<String>()
        for (i in 0 until gallery.length()) {
            gallery.optString(i).takeIf { it.startsWith("https://") }?.let(urls::add)
        }
        if (urls.isEmpty()) product.optString("image").takeIf { it.startsWith("https://") }?.let(urls::add)
        var index = 0

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = rounded(ink, Color.rgb(0, 95, 65), 12)
        }
        content.addView(image, LinearLayout.LayoutParams(-1, dp(250)))
        val counter = label("", 11f, accent, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(7), 0, dp(3))
        }
        content.addView(counter)
        content.addView(label(product.optString("name"), 18f, Color.WHITE, true).apply {
            setPadding(0, dp(5), 0, dp(4))
        })
        content.addView(label(product.optString("description"), 12f, muted, false))
        content.addView(label("Sample item • No verified seller or price attached", 10f, accent, true).apply {
            setPadding(0, dp(8), 0, dp(4))
        })
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val previous = Button(context).apply { text = "‹ Previous"; isAllCaps = false }
        val next = Button(context).apply { text = "Next ›"; isAllCaps = false }
        controls.addView(previous, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(5) })
        controls.addView(next, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(5) })
        content.addView(controls)
        val dialog = AlertDialog.Builder(context).setTitle("PRODUCT INSPECTOR").setView(content).setPositiveButton("Close", null).create()

        fun render() {
            counter.text = if (urls.isEmpty()) "No product images available" else "IMAGE ${index + 1} OF ${urls.size}"
            previous.isEnabled = urls.size > 1
            next.isEnabled = urls.size > 1
            if (urls.isNotEmpty()) loadImage(urls[index]) { bitmap ->
                if (bitmap != null) image.setImageBitmap(bitmap)
            }
        }
        previous.setOnClickListener {
            if (urls.isNotEmpty()) { index = (index - 1 + urls.size) % urls.size; render() }
        }
        next.setOnClickListener {
            if (urls.isNotEmpty()) { index = (index + 1) % urls.size; render() }
        }
        dialog.setOnShowListener { render() }
        dialog.show()
    }

    private fun loadImage(url: String, done: (android.graphics.Bitmap?) -> Unit) {
        if (!url.startsWith("https://")) { done(null); return }
        thread {
            var connection: HttpURLConnection? = null
            val bitmap = try {
                connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 10000
                connection.readTimeout = 15000
                connection.instanceFollowRedirects = true
                connection.inputStream.use { BitmapFactory.decodeStream(it) }
            } catch (_: Exception) { null }
            finally { connection?.disconnect() }
            (context as? android.app.Activity)?.runOnUiThread { done(bitmap) }
        }
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean) =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }

    private fun rounded(fill: Int, stroke: Int, radius: Int) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1), stroke)
        }
}
