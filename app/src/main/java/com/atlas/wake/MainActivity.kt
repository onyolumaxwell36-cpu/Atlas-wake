
package com.atlas.wake

import android.Manifest
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {

    private lateinit var statusText: TextView
    private lateinit var responseText: TextView
    private lateinit var orbView: AtlasOrbView
    private lateinit var suggestionContainer: LinearLayout
    private var pendingSuggestions: List<String> = emptyList()

    // The owner chooses this during first-run setup. It is stored locally
    // so each ATLAS installation can use its owner's preferred form of address.
    private val ownerPreferences by lazy {
        getSharedPreferences("atlas_owner_profile", MODE_PRIVATE)
    }
    private var ownerTitle: String = ""
    private var ownerSetupDialogVisible = false

    private var visionDialog: AlertDialog? = null
    private var visionStatusText: TextView? = null
    private var visionResultText: TextView? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var stopSpeechRecognizer: SpeechRecognizer? = null
    private lateinit var textToSpeech: TextToSpeech

    private var ttsReady = false
    private var isAtlasSpeaking = false
    private var restartingListening = false
    private var stopListenerRestartPending = false
    private var activityInBackground = false

    private val mainHandler = Handler(Looper.getMainLooper())

    private val conversation = mutableListOf<ChatMessage>()

    private val atlasApiUrl =
        "https://atlas-wake.vercel.app/api/chat"

    data class ChatMessage(
        val role: String,
        val content: String
    )

    private val restartStopListener = Runnable {
        stopListenerRestartPending = false

        if (isAtlasSpeaking && !isFinishing) {
            startStopCommandListener()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        createInterface()

        textToSpeech = TextToSpeech(this, this)

        textToSpeech.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {

                 override fun onStart(utteranceId: String?) {
    runOnUiThread {
        isAtlasSpeaking = true
        statusText.text = "ATLAS • SPEAKING"
        orbView.setSpeaking(true)

        // Start listening for Stop while ATLAS speaks.
        startStopCommandListener()
    }
}

                override fun onDone(utteranceId: String?) {
                    runOnUiThread {
                        if (!isAtlasSpeaking) return@runOnUiThread

                        isAtlasSpeaking = false
                        stopListenerRestartPending = false
                        mainHandler.removeCallbacks(restartStopListener)

                        destroyStopCommandListener()

                        orbView.setSpeaking(false)
                        statusText.text = "ATLAS • LISTENING"

                        if (activityInBackground) {
                            startBackgroundWakeService(AtlasListeningService.ACTION_START_LISTENING)
                        } else {
                            restartListening()
                        }
                    }
                }

                @Deprecated("Deprecated by Android")
                override fun onError(utteranceId: String?) {
                    runOnUiThread {
                        isAtlasSpeaking = false
                        destroyStopCommandListener()
                        orbView.setSpeaking(false)
                        statusText.text = "ATLAS • LISTENING"
                        if (activityInBackground) {
                            startBackgroundWakeService(AtlasListeningService.ACTION_START_LISTENING)
                        } else {
                            restartListening()
                        }
                    }
                }
            }
        )

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startBackgroundWakeService(AtlasListeningService.ACTION_STOP_LISTENING)
            setupSpeechRecognition()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                100
            )
        }
    }

    private fun startBackgroundWakeService(action: String) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return

        val serviceIntent = Intent(this, AtlasListeningService::class.java).apply {
            this.action = action
        }

        try {
            if (activityInBackground) {
                // The service was started while the activity was visible.
                // Use the already-running foreground service when backgrounded.
                startService(serviceIntent)
            } else {
                ContextCompat.startForegroundService(this, serviceIntent)
            }
        } catch (e: Exception) {
            statusText.text = "ATLAS • BACKGROUND LISTENING UNAVAILABLE"
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)

        if (intent.action == "com.atlas.wake.WAKE_DETECTED") {
            activityInBackground = false
            startBackgroundWakeService(AtlasListeningService.ACTION_STOP_LISTENING)
            if (speechRecognizer == null &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED
            ) {
                setupSpeechRecognition()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activityInBackground = false

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED && !isAtlasSpeaking
        ) {
            startBackgroundWakeService(AtlasListeningService.ACTION_STOP_LISTENING)
            if (speechRecognizer == null) setupSpeechRecognition()
        }
    }

    override fun onStop() {
        activityInBackground = true

        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
        restartingListening = false

        if (!isAtlasSpeaking) {
            destroyStopCommandListener()
            startBackgroundWakeService(AtlasListeningService.ACTION_START_LISTENING)
        }

        super.onStop()
    }

    private fun createInterface() {
        // Immersive full-screen layout: keep the hologram central and large.
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )

        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(10))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.rgb(1, 10, 10),
                    Color.rgb(2, 18, 15),
                    Color.rgb(0, 0, 0)
                )
            )
        }
        setContentView(root)

        val title = TextView(this).apply {
            text = "ATLAS"
            textSize = 27f
            setTextColor(Color.rgb(0, 255, 132))
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = 0.18f
        }
        root.addView(
            title,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(42)
            )
        )

        statusText = TextView(this).apply {
            text = "ATLAS • INITIALIZING"
            textSize = 12f
            setTextColor(Color.rgb(0, 230, 145))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(4))
        }
        root.addView(
            statusText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(28)
            )
        )

        val visionButton = TextView(this).apply {
            text = "◈  OPEN VISION MODE  •  ANALYZE IMAGE"
            textSize = 11f
            letterSpacing = 0.06f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(0, 255, 160))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.rgb(3, 30, 22))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.rgb(0, 170, 105))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { launchVisionPicker() }
        }
        root.addView(
            visionButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(42)
            ).apply { topMargin = dp(4); bottomMargin = dp(4) }
        )

        orbView = AtlasOrbView(this)
        root.addView(
            orbView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        responseText = TextView(this).apply {
            text = "ATLAS is getting ready..."
            textSize = 14f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.rgb(5, 24, 19))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.rgb(0, 120, 72))
            }
        }
        root.addView(
            responseText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(76)
            ).apply {
                topMargin = dp(5)
            }
        )

        suggestionContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(4), dp(2), 0)
            visibility = View.GONE
        }
        root.addView(
            suggestionContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    // ---------------------------------------------------------
    // MAIN SPEECH RECOGNITION
    // ---------------------------------------------------------

    private fun setupSpeechRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            statusText.text = "SPEECH RECOGNITION UNAVAILABLE"
            return
        }

        speechRecognizer?.destroy()

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)

        speechRecognizer?.setRecognitionListener(
            object : RecognitionListener {

                override fun onReadyForSpeech(params: Bundle?) {
                    if (!isAtlasSpeaking) {
                        statusText.text = "ATLAS • LISTENING"
                    }
                }

                override fun onBeginningOfSpeech() {
                    if (!isAtlasSpeaking) {
                        statusText.text = "ATLAS • HEARING YOU"
                    }
                }

                override fun onRmsChanged(rmsdB: Float) {}

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    if (!isAtlasSpeaking) {
                        statusText.text = "ATLAS • PROCESSING"
                    }
                }

                override fun onError(error: Int) {
                    if (!isAtlasSpeaking) {
                        restartListening()
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (isAtlasSpeaking) {
                        return
                    }

                    val matches = results?.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION
                    )

                    val command = matches?.firstOrNull()

                    if (!command.isNullOrBlank()) {
                        handleCommand(command)
                    } else {
                        restartListening()
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    // Normal commands are handled using final results.
                }

                override fun onEvent(
                    eventType: Int,
                    params: Bundle?
                ) {}
            }
        )

        try {
            speechRecognizer?.startListening(createRecognitionIntent(true))
        } catch (_: Exception) {
            statusText.text = "ATLAS • LISTENING RETRY"
        }
    }

    private fun createRecognitionIntent(
        partialResults: Boolean
    ): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE,
                Locale.US.toLanguageTag()
            )
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, partialResults)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
    }

    private fun restartListening() {
        if (isFinishing || isAtlasSpeaking ||
            restartingListening
        ) {
            return
        }

        restartingListening = true

        mainHandler.postDelayed({
            try {
                if (!isFinishing && !isAtlasSpeaking) {
                    // Recreate the recognizer instead of reusing a session
                    // that may have ended or been cancelled during TTS.
                    setupSpeechRecognition()
                }
            } catch (_: Exception) {
                // A later recognition error can trigger another attempt.
            } finally {
                restartingListening = false
            }
        }, 600)
    }

    // ---------------------------------------------------------
    // STOP-WHILE-SPEAKING LISTENER
    // ---------------------------------------------------------

    private fun startStopCommandListener() {
        if (!isAtlasSpeaking || isFinishing) return

        if (!SpeechRecognizer.isRecognitionAvailable(this)) return

        try {
            stopSpeechRecognizer?.destroy()

            stopSpeechRecognizer =
                SpeechRecognizer.createSpeechRecognizer(this)

            stopSpeechRecognizer?.setRecognitionListener(
                object : RecognitionListener {

                    override fun onReadyForSpeech(params: Bundle?) {}

                    override fun onBeginningOfSpeech() {}

                    override fun onRmsChanged(rmsdB: Float) {}

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {}

                    override fun onError(error: Int) {
                        scheduleStopListenerRestart()
                    }

                    override fun onResults(results: Bundle?) {
                        if (!isAtlasSpeaking) return

                        val matches = results?.getStringArrayList(
                            SpeechRecognizer.RESULTS_RECOGNITION
                        )

                        val heard = matches?.firstOrNull()
                            ?.lowercase(Locale.US)
                            ?.trim()
                            .orEmpty()

                        if (isStopCommand(heard)) {
                            stopAtlasSpeaking()
                        } else {
                            scheduleStopListenerRestart()
                        }
                    }

                    override fun onPartialResults(
                        partialResults: Bundle?
                    ) {
                        if (!isAtlasSpeaking) return

                        val matches = partialResults?.getStringArrayList(
                            SpeechRecognizer.RESULTS_RECOGNITION
                        )

                        val heard = matches?.firstOrNull()
                            ?.lowercase(Locale.US)
                            ?.trim()
                            .orEmpty()

                        if (isStopCommand(heard)) {
                            stopAtlasSpeaking()
                        }
                    }

                    override fun onEvent(
                        eventType: Int,
                        params: Bundle?
                    ) {}
                }
            )

            stopSpeechRecognizer?.startListening(
                createRecognitionIntent(true)
            )

        } catch (_: Exception) {
            scheduleStopListenerRestart()
        }
    }

    private fun isStopCommand(heard: String): Boolean {
    val normalized = heard
        .lowercase(Locale.US)
        .replace(Regex("[^a-z ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    return normalized == "stop" ||
        normalized == "stop talking" ||
        normalized == "atlas stop" ||
        normalized == "hey atlas stop" ||
        normalized == "atlas stop talking" ||
        normalized == "hey atlas stop talking" ||
        normalized == "stop atlas" ||
        normalized == "stop speaking" ||
        normalized == "be quiet" ||
        normalized == "atlas be quiet" ||
        normalized == "hey atlas be quiet"
    }

    private fun scheduleStopListenerRestart() {
        if (!isAtlasSpeaking || isFinishing ||
            stopListenerRestartPending
        ) {
            return
        }

        stopListenerRestartPending = true

        mainHandler.postDelayed(
            restartStopListener,
            500
        )
    }

    private fun stopAtlasSpeaking() {
        if (!isAtlasSpeaking) return

        // Set the flag first so that the TTS completion callback
        // cannot restart the stop listener after interruption.
        isAtlasSpeaking = false

        mainHandler.removeCallbacks(restartStopListener)
        stopListenerRestartPending = false

        textToSpeech.stop()

        try {
            stopSpeechRecognizer?.cancel()
        } catch (_: Exception) {}

        destroyStopCommandListener()

        orbView.setSpeaking(false)
        statusText.text = "ATLAS • LISTENING"
        responseText.text = "Okay, I stopped speaking."

        restartListening()
    }

    private fun destroyStopCommandListener() {
        try {
            stopSpeechRecognizer?.cancel()
            stopSpeechRecognizer?.destroy()
        } catch (_: Exception) {}

        stopSpeechRecognizer = null
    }

    // ---------------------------------------------------------
    // COMMAND HANDLING
    // ---------------------------------------------------------

    private fun handleCommand(originalCommand: String) {
        val command = originalCommand.trim()
        val clean = command
            .replace(
                Regex("^(hey\\s+atlas|atlas)[,\\s]*", RegexOption.IGNORE_CASE),
                ""
            )
            .trim()
            .lowercase(Locale.US)

        if (selectPendingSuggestion(clean)) return

        if (clean.isBlank()) {
            speak("Yes${ownerAddressSuffix()}. I'm listening.")
            return
        }

        if (clean in setOf(
                "change how you address me",
                "change how you call me",
                "change my title",
                "set my title"
            )
        ) {
            showOwnerTitleSetup()
            return
        }

        when {
            clean in setOf(
                "stop",
                "stop talking",
                "be quiet",
                "quiet",
                "stop speaking"
            ) -> {
                stopAtlasSpeaking()
                return
            }

            clean in setOf(
                "hello",
                "hi",
                "hello atlas",
                "good morning",
                "good afternoon",
                "good evening"
            ) -> {
                speak("Hello${ownerAddressSuffix()}. I'm ATLAS. How can I help you?")
                return
            }

            clean.contains("your name") ||
                clean == "who are you" -> {
                speak("My name is ATLAS, your personal AI assistant.")
                return
            }

            clean == "time" ||
                clean.contains("what time") ||
                clean.contains("current time") ||
                clean.contains("time now") ||
                clean.contains("time here") ||
                clean.contains("local time") ||
                clean.contains("time in my area") ||
                clean.contains("tell me the time") ||
                clean.contains("check the time") ||
                clean.contains("what is the time") -> {
                // Date() and SimpleDateFormat use Android's current device time
                // and default time zone (Africa/Lagos when set on this phone).
                val time = SimpleDateFormat(
                    "h:mm a",
                    Locale.getDefault()
                ).format(Date())

                speak("The time on your device is $time.")
                return
            }

            clean.contains("what date") ||
                clean.contains("today's date") ||
                clean == "date" -> {
                val date = SimpleDateFormat(
                    "EEEE, MMMM d, yyyy",
                    Locale.US
                ).format(Date())

                speak("Today is $date.")
                return
            }

            clean.contains("battery") -> {
                val manager = getSystemService(BATTERY_SERVICE)
                    as BatteryManager

                val level = manager.getIntProperty(
                    BatteryManager.BATTERY_PROPERTY_CAPACITY
                )

                speak("Your battery level is $level percent.")
                return
            }

            clean == "open youtube" ||
                clean == "youtube" -> {
                openWebsite("https://www.youtube.com")
                return
            }

            clean == "open google" -> {
                openWebsite("https://www.google.com")
                return
            }

            clean.startsWith("search for ") ||
                clean.startsWith("search ") ||
                clean.startsWith("google ") -> {
                val query = clean
                    .removePrefix("search for ")
                    .removePrefix("search ")
                    .removePrefix("google ")
                    .trim()

                if (query.isNotBlank()) {
                    searchGoogle(query)
                } else {
                    speak("What would you like me to search for?")
                }

                return
            }

            clean == "open settings" ||
                clean == "settings" -> {
                try {
                    startActivity(
                        Intent(Settings.ACTION_SETTINGS)
                    )
                } catch (_: Exception) {
                    speak("I couldn't open Settings.")
                }
                return
            }
        }

        askAtlas(command)
    }

    private fun searchGoogle(query: String) {
        val url = "https://www.google.com/search?q=" +
            Uri.encode(query)

        openWebsite(url)
    }

    private fun openWebsite(url: String) {
        try {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(url)
                )
            )
        } catch (_: Exception) {
            speak("I couldn't open that website.")
        }
    }

    // ---------------------------------------------------------
    // GROQ BACKEND
    // ---------------------------------------------------------

    private fun askAtlas(message: String) {
        runOnUiThread {
            statusText.text = "ATLAS • THINKING"
            responseText.text = "Processing your request..."
        }

        synchronized(conversation) {
            conversation.add(
                ChatMessage("user", message)
            )

            while (conversation.size > 20) {
                conversation.removeAt(0)
            }
        }

        thread {
            var connection: HttpURLConnection? = null

            try {
                connection = (
                    URL(atlasApiUrl).openConnection()
                    as HttpURLConnection
                ).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 30000
                    doOutput = true

                    setRequestProperty(
                        "Content-Type",
                        "application/json"
                    )

                    setRequestProperty(
                        "Accept",
                        "application/json"
                    )
                }

                val history = JSONArray()

                synchronized(conversation) {
                    conversation.dropLast(1).forEach { item ->
                        history.put(
                            JSONObject().apply {
                                put("role", item.role)
                                put("content", item.content)
                            }
                        )
                    }
                }

                val requestBody = JSONObject().apply {
                    put("message", message)
                    put("history", history)
                    put("ownerTitle", ownerTitle)
                }

                connection.outputStream.use { output ->
                    output.write(
                        requestBody.toString().toByteArray(
                            Charsets.UTF_8
                        )
                    )
                }

                val responseCode = connection.responseCode

                val responseStream = if (responseCode in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }

                val responseBody = responseStream
                    ?.bufferedReader()
                    ?.use { it.readText() }
                    .orEmpty()

                val json = JSONObject(
                    responseBody.ifBlank { "{}" }
                )

                if (responseCode !in 200..299) {
                    val error = json.optString(
                        "error",
                        "Server returned HTTP $responseCode"
                    )

                    runOnUiThread {
                        statusText.text = "ATLAS • SERVER ERROR"
                        responseText.text = error
                    }

                    synchronized(conversation) {
                        if (conversation.lastOrNull()?.role == "user") {
                            conversation.removeAt(conversation.lastIndex)
                        }
                    }

                    return@thread
                }

                val reply = json.optString(
                    "reply",
                    "I received an empty response from my server."
                )
                val suggestionsJson = json.optJSONArray("suggestions")
                val suggestions = mutableListOf<String>()
                if (suggestionsJson != null) {
                    for (index in 0 until minOf(suggestionsJson.length(), 3)) {
                        val suggestion = suggestionsJson.optString(index).trim()
                        if (suggestion.isNotBlank()) suggestions.add(suggestion)
                    }
                }

                synchronized(conversation) {
                    conversation.add(
                        ChatMessage("assistant", reply)
                    )

                    while (conversation.size > 20) {
                        conversation.removeAt(0)
                    }
                }

                runOnUiThread {
                    showSuggestions(suggestions)
                    speak(reply)
                }

            } catch (e: Exception) {
                runOnUiThread {
                    statusText.text = "ATLAS • CONNECTION ERROR"
                    responseText.text =
                        "I couldn't connect to my server. " +
                        "Please check your internet connection."
                }

            } finally {
                connection?.disconnect()
            }
        }
    }


    // ---------------------------------------------------------
    // ATLAS VISION MODE
    // ---------------------------------------------------------

    private fun launchVisionPicker() {
        try {
            speechRecognizer?.cancel()
            statusText.text = "ATLAS • OPENING IMAGE LIBRARY"
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            startActivityForResult(
                Intent.createChooser(intent, "Choose an image for ATLAS Vision"),
                2201
            )
        } catch (_: Exception) {
            statusText.text = "ATLAS • IMAGE PICKER UNAVAILABLE"
            restartListening()
        }
    }

    @Deprecated("Deprecated by Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 2201) return

        activityInBackground = false
        startBackgroundWakeService(AtlasListeningService.ACTION_STOP_LISTENING)
        if (speechRecognizer == null &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            setupSpeechRecognition()
        }

        val imageUri = if (resultCode == RESULT_OK) data?.data else null
        if (imageUri == null) {
            statusText.text = "ATLAS • LISTENING"
            restartListening()
            return
        }

        statusText.text = "ATLAS • LOADING IMAGE"
        responseText.text = "Preparing image for visual analysis..."

        thread {
            try {
                val prepared = prepareVisionImage(imageUri)
                runOnUiThread {
                    showVisionPreview(prepared.first, prepared.second)
                    statusText.text = "ATLAS • IMAGE READY"
                }
            } catch (_: Exception) {
                runOnUiThread {
                    statusText.text = "ATLAS • IMAGE ERROR"
                    responseText.text = "I couldn't open that image. Please choose another picture."
                    restartListening()
                }
            }
        }
    }

    private fun prepareVisionImage(uri: Uri): Pair<Bitmap, String> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri).use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("Unsupported image")
        }

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > 1600 ||
            bounds.outHeight / sampleSize > 1600
        ) {
            sampleSize *= 2
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = contentResolver.openInputStream(uri).use { stream ->
            BitmapFactory.decodeStream(stream, null, options)
        } ?: throw IllegalArgumentException("Image decoding failed")

        val longestSide = maxOf(decoded.width, decoded.height)
        val bitmap = if (longestSide > 1280) {
            val scale = 1280f / longestSide.toFloat()
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true
            ).also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }

        var jpegBytes = ByteArray(0)
        for (quality in listOf(82, 72, 62, 52, 42)) {
            val output = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
            jpegBytes = output.toByteArray()
            if (jpegBytes.size <= 1_500_000) break
        }
        if (jpegBytes.isEmpty() || jpegBytes.size > 1_800_000) {
            bitmap.recycle()
            throw IllegalArgumentException("Image is too large to send")
        }

        val encoded = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        return Pair(bitmap, "data:image/jpeg;base64,$encoded")
    }

    private fun showVisionPreview(bitmap: Bitmap, imageData: String) {
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(12))
            setBackgroundColor(Color.rgb(2, 14, 12))
        }

        val heading = TextView(this).apply {
            text = "ATLAS  /  VISION SYSTEM"
            textSize = 17f
            letterSpacing = 0.1f
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            setTextColor(Color.rgb(0, 255, 150))
            gravity = Gravity.CENTER
        }
        content.addView(heading)

        val subheading = TextView(this).apply {
            text = "VISUAL INPUT ACQUIRED"
            textSize = 10f
            letterSpacing = 0.12f
            setTextColor(Color.rgb(100, 220, 175))
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, dp(12))
        }
        content.addView(subheading)

        val imageFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.rgb(0, 25, 19))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.rgb(0, 210, 125))
            }
        }
        val preview = ImageView(this).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Selected image for ATLAS visual analysis"
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        imageFrame.addView(
            preview,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        imageFrame.addView(
            VisionScanOverlay(this),
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        content.addView(
            imageFrame,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(220)
            )
        )

        val status = TextView(this).apply {
            text = "IMAGE RECEIVED  •  READY FOR ANALYSIS"
            textSize = 10f
            letterSpacing = 0.04f
            setTextColor(Color.rgb(0, 235, 145))
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(8))
        }
        visionStatusText = status
        content.addView(status)

        val promptInput = EditText(this).apply {
            hint = "What would you like ATLAS to examine? (optional)"
            setHintTextColor(Color.rgb(125, 155, 145))
            setTextColor(Color.WHITE)
            textSize = 13f
            minLines = 2
            maxLines = 3
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.rgb(5, 28, 22))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.rgb(0, 105, 70))
            }
        }
        content.addView(
            promptInput,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        )

        val result = TextView(this).apply {
            text = "ATLAS is standing by."
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(4), dp(10), dp(4), dp(4))
        }
        visionResultText = result
        content.addView(
            result,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val analyzeButton = TextView(this).apply {
            text = "◈  ANALYZE IMAGE"
            textSize = 12f
            letterSpacing = 0.08f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply {
                setColor(Color.rgb(0, 235, 135))
                cornerRadius = dp(12).toFloat()
            }
            setPadding(dp(12), dp(13), dp(12), dp(13))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                analyzeImage(
                    imageData,
                    promptInput.text.toString().trim(),
                    status,
                    result,
                    this
                )
            }
        }
        content.addView(
            analyzeButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        )

        visionDialog = AlertDialog.Builder(this)
            .setView(content)
            .setNegativeButton("CLOSE", null)
            .create()
        visionDialog?.setOnDismissListener {
            visionStatusText = null
            visionResultText = null
            visionDialog = null
            restartListening()
        }
        visionDialog?.show()
    }

    private fun analyzeImage(
        imageData: String,
        userPrompt: String,
        status: TextView,
        resultView: TextView,
        actionView: TextView
    ) {
        val prompt = userPrompt.ifBlank {
            "Carefully analyze this image. Describe what is clearly visible, identify relevant objects and details, and explain anything useful. Do not guess details that cannot be confirmed from the image."
        }

        status.text = "SCANNING IMAGE  •  SENDING TO ATLAS VISION"
        resultView.text = "Examining visual details..."
        actionView.text = "ANALYZING..."
        actionView.isEnabled = false
        actionView.alpha = 0.65f
        statusText.text = "ATLAS • VISION ANALYSIS ACTIVE"

        thread {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(atlasApiUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 20000
                    readTimeout = 60000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                }

                val requestBody = JSONObject().apply {
                    put("message", prompt)
                    put("imageData", imageData)
                    put("ownerTitle", ownerTitle)
                }

                connection.outputStream.use { output ->
                    output.write(requestBody.toString().toByteArray(Charsets.UTF_8))
                }

                val responseCode = connection.responseCode
                val responseBody = (if (responseCode in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                })?.bufferedReader()?.use { it.readText() }.orEmpty()

                val json = JSONObject(responseBody.ifBlank { "{}" })
                if (responseCode !in 200..299) {
                    val error = json.optString(
                        "reply",
                        "ATLAS could not analyze this image. Please try again."
                    )
                    runOnUiThread {
                        status.text = "VISION ANALYSIS FAILED"
                        resultView.text = error
                        actionView.text = "TRY AGAIN"
                        actionView.isEnabled = true
                        actionView.alpha = 1f
                        statusText.text = "ATLAS • VISION ERROR"
                    }
                    return@thread
                }

                val reply = json.optString(
                    "reply",
                    "I received the image, but I couldn't produce an analysis."
                )
                val suggestionsJson = json.optJSONArray("suggestions")
                val suggestions = mutableListOf<String>()
                if (suggestionsJson != null) {
                    for (index in 0 until minOf(suggestionsJson.length(), 3)) {
                        val item = suggestionsJson.optString(index).trim()
                        if (item.isNotBlank()) suggestions.add(item)
                    }
                }

                synchronized(conversation) {
                    conversation.add(ChatMessage("user", "[Image analysis] $prompt"))
                    conversation.add(ChatMessage("assistant", reply))
                    while (conversation.size > 20) conversation.removeAt(0)
                }

                runOnUiThread {
                    status.text = "VISION ANALYSIS COMPLETE"
                    resultView.text = reply
                    actionView.text = "ANALYSIS COMPLETE"
                    actionView.isEnabled = false
                    showSuggestions(suggestions)
                    speak(reply)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    status.text = "VISION CONNECTION ERROR"
                    resultView.text = "I couldn't connect to the vision service. Check your internet connection and try again."
                    actionView.text = "TRY AGAIN"
                    actionView.isEnabled = true
                    actionView.alpha = 1f
                    statusText.text = "ATLAS • CONNECTION ERROR"
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun showSuggestions(suggestions: List<String>) {
        pendingSuggestions = suggestions.take(3)
        suggestionContainer.removeAllViews()
        if (pendingSuggestions.isEmpty()) {
            suggestionContainer.visibility = View.GONE
            return
        }

        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val heading = TextView(this).apply {
            text = "SUGGESTED NEXT ACTIONS  •  SAY A NUMBER OR TAP"
            textSize = 9f
            letterSpacing = 0.08f
            setTextColor(Color.rgb(0, 220, 135))
            setPadding(dp(4), dp(2), dp(4), dp(5))
        }
        suggestionContainer.addView(heading)

        pendingSuggestions.forEachIndexed { index, suggestion ->
            val option = TextView(this).apply {
                text = "${index + 1}.  $suggestion"
                textSize = 12f
                maxLines = 2
                setTextColor(Color.WHITE)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(4, 34, 25))
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), Color.rgb(0, 125, 78))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val selected = pendingSuggestions.getOrNull(index) ?: return@setOnClickListener
                    pendingSuggestions = emptyList()
                    suggestionContainer.visibility = View.GONE
                    handleCommand(selected)
                }
            }
            suggestionContainer.addView(
                option,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) }
            )
        }
        suggestionContainer.visibility = View.VISIBLE
    }

    private fun selectPendingSuggestion(command: String): Boolean {
        if (pendingSuggestions.isEmpty()) return false
        val normalized = command.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val numberWords = mapOf(
            "one" to 0, "1" to 0, "first" to 0,
            "two" to 1, "2" to 1, "second" to 1,
            "three" to 2, "3" to 2, "third" to 2
        )
        val numberMatch = Regex("^(?:option |suggestion |number )?(one|two|three|1|2|3|first|second|third)$")
            .matchEntire(normalized)
        val selectedIndex = numberMatch?.groupValues?.get(1)?.let { numberWords[it] }
        val selectedText = if (selectedIndex != null) {
            pendingSuggestions.getOrNull(selectedIndex)
        } else {
            pendingSuggestions.firstOrNull { candidate ->
                val candidateWords = candidate.lowercase(Locale.US)
                    .split(Regex("[^a-z0-9]+"))
                    .filter { it.length > 3 }
                candidateWords.count { normalized.contains(it) } >= 2
            }
        } ?: return false

        pendingSuggestions = emptyList()
        suggestionContainer.visibility = View.GONE
        handleCommand(selectedText)
        return true
    }

    private fun ownerAddressSuffix(): String =
        ownerTitle.trim().takeIf { it.isNotEmpty() }?.let { ", $it" }.orEmpty()

    private fun showOwnerTitleSetup() {
        if (ownerSetupDialogVisible || isFinishing) return
        ownerSetupDialogVisible = true

        val choices = arrayOf("Sir", "Ma'am", "No title", "Custom title")
        AlertDialog.Builder(this)
            .setTitle("Personalize ATLAS")
            .setMessage("How should ATLAS address its owner?")
            .setItems(choices) { _, which ->
                ownerSetupDialogVisible = false
                when (which) {
                    0 -> saveOwnerTitle("Sir")
                    1 -> saveOwnerTitle("Ma'am")
                    2 -> saveOwnerTitle("")
                    3 -> showCustomOwnerTitleDialog()
                }
            }
            .setOnCancelListener {
                ownerSetupDialogVisible = false
            }
            .show()
    }

    private fun showCustomOwnerTitleDialog() {
        val titleInput = EditText(this).apply {
            hint = "Enter a title or preferred form of address"
            setSingleLine(true)
            setText(ownerTitle)
            setSelection(text.length)
        }

        AlertDialog.Builder(this)
            .setTitle("Custom form of address")
            .setView(titleInput)
            .setPositiveButton("Save") { _, _ ->
                saveOwnerTitle(titleInput.text.toString().trim())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveOwnerTitle(title: String) {
        ownerTitle = title.take(32)
        ownerPreferences.edit().putString("owner_title", ownerTitle).apply()
        if (ttsReady) {
            speak(
                if (ownerTitle.isBlank()) {
                    "Understood. I'll address you without a title."
                } else {
                    "Understood${ownerAddressSuffix()}. I'll address you that way."
                }
            )
        }
    }

    // ---------------------------------------------------------
    // TEXT TO SPEECH
    // ---------------------------------------------------------

    private fun speak(message: String) {
    runOnUiThread {
        responseText.text = message

        if (!ttsReady) {
            statusText.text = "ATLAS • VOICE NOT READY"
            return@runOnUiThread
        }

        // Stop the main recognizer before speaking.
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {}

        mainHandler.removeCallbacks(restartStopListener)
        stopListenerRestartPending = false
        destroyStopCommandListener()

        isAtlasSpeaking = false
        orbView.setSpeaking(false)

        val result = textToSpeech.speak(
            message,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "ATLAS_RESPONSE"
        )

        if (result == TextToSpeech.ERROR) {
            statusText.text = "ATLAS • TTS ERROR"
            isAtlasSpeaking = false
            orbView.setSpeaking(false)
            restartListening()
        } else {
            statusText.text = "ATLAS • PREPARING VOICE"
        }
    }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val languageResult = textToSpeech.setLanguage(Locale.US)

            textToSpeech.setSpeechRate(0.95f)
            textToSpeech.setPitch(1.0f)

            ttsReady =
                languageResult != TextToSpeech.LANG_MISSING_DATA &&
                languageResult != TextToSpeech.LANG_NOT_SUPPORTED

            runOnUiThread {
                if (ttsReady) {
                    statusText.text = "ATLAS • ONLINE"
                    if (ownerPreferences.contains("owner_title")) {
                        ownerTitle = ownerPreferences.getString("owner_title", "").orEmpty()
                        speak("ATLAS online${ownerAddressSuffix()}.")
                    } else {
                        showOwnerTitleSetup()
                    }
                } else {
                    statusText.text = "ATLAS • VOICE UNAVAILABLE"
                    responseText.text =
                        "The selected text-to-speech language is unavailable."
                }
            }
        } else {
            runOnUiThread {
                statusText.text = "ATLAS • TTS INITIALIZATION FAILED"
            }
        }
    }

    // ---------------------------------------------------------
    // PERMISSIONS AND CLEANUP
    // ---------------------------------------------------------

    override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<String>,
    grantResults: IntArray
) {
    super.onRequestPermissionsResult(
        requestCode,
        permissions,
        grantResults
    )

    if (requestCode == 100 &&
        grantResults.isNotEmpty() &&
        grantResults[0] == PackageManager.PERMISSION_GRANTED
    ) {
        startBackgroundWakeService(AtlasListeningService.ACTION_STOP_LISTENING)
        setupSpeechRecognition()
    } else if (requestCode == 100) {
        statusText.text = "ATLAS • MICROPHONE PERMISSION REQUIRED"
    }
}

    override fun onDestroy() {
        isAtlasSpeaking = false

        mainHandler.removeCallbacksAndMessages(null)

        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}

        try {
            stopSpeechRecognizer?.cancel()
            stopSpeechRecognizer?.destroy()
        } catch (_: Exception) {}

        speechRecognizer = null
        stopSpeechRecognizer = null

        if (::textToSpeech.isInitialized) {
            textToSpeech.stop()
            textToSpeech.shutdown()
        }

        super.onDestroy()
    }
}


/**
 * A lightweight HUD overlay for the selected image. The moving scan line is
 * an interface animation; the actual image analysis is performed by the server.
 */
private class VisionScanOverlay(context: android.content.Context) : View(context) {
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 0, 255, 145)
        strokeWidth = 2.5f
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(45, 0, 255, 145)
        style = Paint.Style.FILL
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 0, 255, 160)
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private var scanProgress = 0f
    private var animator: ValueAnimator? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1900
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener {
                scanProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = 13f
        val corner = 27f
        val right = width - inset
        val bottom = height - inset
        val scanY = inset + (height - inset * 2) * scanProgress

        canvas.drawRect(inset, scanY - 8f, right, scanY + 8f, glowPaint)
        canvas.drawLine(inset, scanY, right, scanY, linePaint)

        // Four corner brackets frame the image like a visual-analysis HUD.
        canvas.drawLine(inset, inset, inset + corner, inset, cornerPaint)
        canvas.drawLine(inset, inset, inset, inset + corner, cornerPaint)
        canvas.drawLine(right - corner, inset, right, inset, cornerPaint)
        canvas.drawLine(right, inset, right, inset + corner, cornerPaint)
        canvas.drawLine(inset, bottom - corner, inset, bottom, cornerPaint)
        canvas.drawLine(inset, bottom, inset + corner, bottom, cornerPaint)
        canvas.drawLine(right - corner, bottom, right, bottom, cornerPaint)
        canvas.drawLine(right, bottom - corner, right, bottom, cornerPaint)
    }
}
