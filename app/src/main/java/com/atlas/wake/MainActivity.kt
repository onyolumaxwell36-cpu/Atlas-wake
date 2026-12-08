
package com.atlas.wake

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {

    private lateinit var statusText: TextView
    private lateinit var responseText: TextView
    private lateinit var activityText: TextView
    private lateinit var orbView: AtlasOrbView
    private val activityEntries = mutableListOf<String>()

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
        showActivity("SPEAKING RESPONSE")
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
                        showActivity("RESPONSE COMPLETE • READY FOR NEXT COMMAND")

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
        activityText = TextView(this).apply {
            text = "> SYSTEM READY\n> ACTIVITY FEED INITIALIZED"
            textSize = 10f
            setTextColor(Color.rgb(0, 220, 125))
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(7), dp(12), dp(7))
            maxLines = 3
            background = GradientDrawable().apply {
                setColor(Color.rgb(3, 18, 15))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.rgb(0, 85, 55))
            }
        }
        root.addView(
            activityText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(66)
            ).apply { topMargin = dp(5) }
        )

        root.addView(
            responseText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(62)
            ).apply {
                topMargin = dp(5)
            }
        )
    }

    private fun showActivity(message: String) {
        runOnUiThread {
            val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                .format(Date())
            activityEntries.add("> $timestamp  $message")
            while (activityEntries.size > 3) activityEntries.removeAt(0)
            activityText.text = activityEntries.joinToString("\n")
        }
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
                        showActivity("MICROPHONE READY • LISTENING")
                    }
                }

                override fun onBeginningOfSpeech() {
                    if (!isAtlasSpeaking) {
                        statusText.text = "ATLAS • HEARING YOU"
                        showActivity("VOICE INPUT DETECTED")
                    }
                }

                override fun onRmsChanged(rmsdB: Float) {}

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    if (!isAtlasSpeaking) {
                        statusText.text = "ATLAS • PROCESSING"
                        showActivity("VOICE CAPTURE COMPLETE • DECODING COMMAND")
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
        showActivity("COMMAND RECEIVED • ROUTING REQUEST")
        val command = originalCommand.trim()
        val clean = command
            .replace(
                Regex("^(hey\\s+atlas|atlas)[,\\s]*", RegexOption.IGNORE_CASE),
                ""
            )
            .trim()
            .lowercase(Locale.US)

        if (clean.isBlank()) {
            speak("Yes, I'm listening.")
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
                speak("Hello! I'm ATLAS. How can I help you?")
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
            showActivity("CONNECTING TO ATLAS AI SERVICE")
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
                    conversation.forEach { item ->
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
                }

                connection.outputStream.use { output ->
                    output.write(
                        requestBody.toString().toByteArray(
                            Charsets.UTF_8
                        )
                    )
                }
                showActivity("REQUEST SENT • AI SERVICE PROCESSING")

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
                showActivity("RESPONSE RECEIVED • PREPARING OUTPUT")

                synchronized(conversation) {
                    conversation.add(
                        ChatMessage("assistant", reply)
                    )

                    while (conversation.size > 20) {
                        conversation.removeAt(0)
                    }
                }

                runOnUiThread {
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
    // TEXT TO SPEECH
    // ---------------------------------------------------------

    private fun speak(message: String) {
    runOnUiThread {
        responseText.text = message
        showActivity("VOICE OUTPUT QUEUED")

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
                    speak("ATLAS online.")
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
