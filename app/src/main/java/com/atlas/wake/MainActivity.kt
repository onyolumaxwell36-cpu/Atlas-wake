
package com.atlas.wake

import android.Manifest
import android.app.AlertDialog
import android.widget.EditText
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
    private lateinit var orbView: AtlasOrbView
    private lateinit var suggestionContainer: LinearLayout
    private lateinit var visualContainer: LinearLayout
    private lateinit var atlasTitleView: TextView
    private var visualWorkspaceOpen = false
    private var pendingSuggestions: List<String> = emptyList()

    private lateinit var accountStatusText: TextView
    private val ownerPreferences by lazy { getSharedPreferences("atlas_owner_preferences", MODE_PRIVATE) }
    @Volatile private var ownerTitle: String = ""
    private val sessionStore by lazy { AtlasSessionStore(this) }
    @Volatile private var currentSession: AtlasSession? = null
    @Volatile private var cloudConversationId: String? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var stopSpeechRecognizer: SpeechRecognizer? = null
    private lateinit var textToSpeech: TextToSpeech

    private var ttsReady = false
    private var isAtlasSpeaking = false
    @Volatile private var activeMediaPlayer: android.media.MediaPlayer? = null
    @Volatile private var voiceRequestId: Long = 0L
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
        restoreAccountSession()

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

        atlasTitleView = TextView(this).apply {
            text = "ATLAS"
            textSize = 27f
            setTextColor(Color.rgb(0, 255, 132))
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = 0.18f
        }
        root.addView(
            atlasTitleView,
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

        accountStatusText = TextView(this).apply {
            text = "ACCOUNT • NOT SIGNED IN  |  TAP TO SIGN IN"
            textSize = 10f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(0, 230, 145))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.rgb(4, 30, 23))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.rgb(0, 125, 78))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { showAccountDialog() }
        }
        root.addView(accountStatusText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(42)
        ).apply { bottomMargin = dp(4) })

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
        visualContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        root.addView(visualContainer, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
    }

    private fun cloudPayload(action: String) = JSONObject().put("action", action)

    private fun loadCloudAccountData(session: AtlasSession) {
        thread {
            try {
                val profile = AtlasCloudApi.request(session, cloudPayload("load_profile"))
                val cloudTitle = profile.optString("ownerTitle", "")
                if (cloudTitle.isNotBlank() || !ownerPreferences.contains("owner_title")) {
                    ownerTitle = cloudTitle
                    ownerPreferences.edit().putString("owner_title", cloudTitle).apply()
                } else {
                    ownerTitle = ownerPreferences.getString("owner_title", "").orEmpty()
                    saveOwnerTitleToCloud(ownerTitle)
                }
                val cloud = AtlasCloudApi.request(session, cloudPayload("sync_conversation"))
                cloudConversationId = cloud.optString("conversationId").takeIf { it.isNotBlank() }
                val rows = cloud.optJSONArray("messages")
                if (rows != null) {
                    synchronized(conversation) {
                        conversation.clear()
                        for (i in 0 until rows.length()) {
                            val item = rows.optJSONObject(i) ?: continue
                            val role = item.optString("role")
                            val content = item.optString("content")
                            if (role in setOf("user", "assistant") && content.isNotBlank()) {
                                conversation.add(ChatMessage(role, content))
                            }
                        }
                        while (conversation.size > 20) conversation.removeAt(0)
                    }
                }
                runOnUiThread {
                    updateAccountStatus()
                    statusText.text = "ATLAS • CLOUD SYNC READY"
                }
            } catch (error: Exception) {
                runOnUiThread {
                    statusText.text = "ATLAS • CLOUD SYNC UNAVAILABLE"
                }
            }
        }
    }

    private fun saveOwnerTitleToCloud(title: String) {
        val session = currentSession ?: return
        thread {
            try {
                AtlasCloudApi.request(session, JSONObject()
                    .put("action", "save_profile")
                    .put("ownerTitle", title.take(32)))
            } catch (_: Exception) {
                // Keep the local preference; retry cloud sync on next account load.
            }
        }
    }

    private fun syncCompletedTurnToCloud(userMessage: String, assistantMessage: String) {
        val session = currentSession ?: return
        thread {
            try {
                var id = cloudConversationId
                if (id.isNullOrBlank()) {
                    val cloud = AtlasCloudApi.request(session, cloudPayload("sync_conversation"))
                    id = cloud.optString("conversationId")
                    cloudConversationId = id.takeIf { it.isNotBlank() }
                }
                if (id.isNullOrBlank()) return@thread
                listOf("user" to userMessage, "assistant" to assistantMessage).forEach { item ->
                    AtlasCloudApi.request(session, JSONObject()
                        .put("action", "append_message")
                        .put("conversationId", id)
                        .put("role", item.first)
                        .put("content", item.second))
                }
            } catch (_: Exception) {
                runOnUiThread { statusText.text = "ATLAS • CLOUD SYNC WILL RETRY LATER" }
            }
        }
    }

    private fun updateAccountStatus() {
        runOnUiThread {
            val email = currentSession?.email
            accountStatusText.text = if (email.isNullOrBlank()) {
                "ACCOUNT • NOT SIGNED IN  |  TAP TO SIGN IN"
            } else {
                "ACCOUNT • ${email}  |  TAP TO MANAGE"
            }
        }
    }

    private fun showAccountDialog() {
        val session = currentSession
        if (session != null) {
            AlertDialog.Builder(this)
                .setTitle("ATLAS account")
                .setMessage("Signed in as ${session.email}")
                .setPositiveButton("Sign out") { _, _ -> signOutAccount() }
                .setNegativeButton("Close", null)
                .show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("Connect your ATLAS account")
            .setMessage("Sign in to sync your ATLAS account across devices.")
            .setPositiveButton("Sign in") { _, _ -> showCredentialsDialog(false) }
            .setNeutralButton("Create account") { _, _ -> showCredentialsDialog(true) }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun showCredentialsDialog(createAccount: Boolean) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 12, 48, 0)
        }
        val emailInput = EditText(this).apply {
            hint = "Email address"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val passwordInput = EditText(this).apply {
            hint = "Password (at least 8 characters)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(emailInput)
        layout.addView(passwordInput)
        AlertDialog.Builder(this)
            .setTitle(if (createAccount) "Create ATLAS account" else "Sign in to ATLAS")
            .setView(layout)
            .setPositiveButton(if (createAccount) "Create account" else "Sign in") { _, _ ->
                val email = emailInput.text.toString().trim()
                val password = passwordInput.text.toString()
                performAccountRequest(if (createAccount) "signup" else "signin", email, password)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun performAccountRequest(action: String, email: String, password: String) {
        statusText.text = "ATLAS • CONNECTING ACCOUNT"
        thread {
            try {
                val result = AtlasAccountApi.request(action, email, password)
                val access = result.optString("access_token")
                val refresh = result.optString("refresh_token")
                if (access.isBlank() || refresh.isBlank()) {
                    runOnUiThread {
                        AlertDialog.Builder(this)
                            .setTitle("Check your email")
                            .setMessage("ATLAS sent an email confirmation link to $email. Open that email, confirm your account, then return here and sign in.")
                            .setPositiveButton("OK", null)
                            .show()
                        statusText.text = "ATLAS • EMAIL CONFIRMATION REQUIRED"
                    }
                    return@thread
                }
                val user = result.optJSONObject("user")
                val expiresIn = result.optLong("expires_in", 3600L)
                val session = AtlasSession(access, refresh,
                    System.currentTimeMillis() / 1000L + expiresIn,
                    user?.optString("email", email) ?: email)
                sessionStore.save(session)
                currentSession = session
                loadCloudAccountData(session)
                runOnUiThread {
                    updateAccountStatus()
                    statusText.text = "ATLAS • ACCOUNT CONNECTED"
                    speak("Your ATLAS account is now connected.")
                }
            } catch (error: Exception) {
                runOnUiThread {
                    statusText.text = "ATLAS • ACCOUNT ERROR"
                    responseText.text = error.message ?: "Could not connect your account."
                }
            }
        }
    }

    private fun signOutAccount() {
        val session = currentSession ?: return
        thread {
            try {
                AtlasAccountApi.request("signout", accessToken = session.accessToken)
            } catch (_: Exception) {
                // The local encrypted session is cleared even if the device is offline.
            } finally {
                sessionStore.clear()
                currentSession = null
                updateAccountStatus()
                runOnUiThread { statusText.text = "ATLAS • SIGNED OUT ON THIS DEVICE" }
            }
        }
    }

    private fun restoreAccountSession() {
        val saved = sessionStore.load() ?: run {
            updateAccountStatus()
            return
        }
        thread {
            try {
                val result = AtlasAccountApi.request("refresh", refreshToken = saved.refreshToken)
                val access = result.optString("access_token")
                val refresh = result.optString("refresh_token")
                if (access.isBlank() || refresh.isBlank()) throw IllegalStateException("Session refresh failed.")
                val user = result.optJSONObject("user")
                val session = AtlasSession(access, refresh,
                    System.currentTimeMillis() / 1000L + result.optLong("expires_in", 3600L),
                    user?.optString("email", saved.email) ?: saved.email)
                sessionStore.save(session)
                currentSession = session
                loadCloudAccountData(session)
            } catch (_: Exception) {
                // Preserve the encrypted refresh token if the device is temporarily offline.
                currentSession = saved
            }
            updateAccountStatus()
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
        if (!isAtlasSpeaking && activeMediaPlayer == null) return
        voiceRequestId++
        try { activeMediaPlayer?.stop() } catch (_: Exception) {}
        try { activeMediaPlayer?.release() } catch (_: Exception) {}
        activeMediaPlayer = null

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

    private fun showVisualResult(payload: JSONObject?) {
        if (payload == null) return
        val type = payload.optString("type", "cards")
        val valid = when (type) {
            "matrix" -> (payload.optJSONArray("rows")?.length() ?: 0) > 0
            "table" -> (payload.optJSONArray("headers")?.length() ?: 0) > 0 && (payload.optJSONArray("rows")?.length() ?: 0) > 0
            "chart" -> (payload.optJSONArray("labels")?.length() ?: 0) > 0 && (payload.optJSONArray("values")?.length() ?: 0) > 0
            "diagram" -> (payload.optJSONArray("nodes")?.length() ?: 0) > 0
            else -> (payload.optJSONArray("items")?.length() ?: 0) > 0
        }
        if (!valid) return
        visualContainer.removeAllViews()
        val closeBar = TextView(this).apply {
            text = "‹  CLOSE DISPLAY  •  RETURN TO ATLAS"
            textSize = 11f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Color.rgb(0, 245, 145))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.rgb(4, 34, 25))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.rgb(0, 150, 92))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { closeVisualWorkspace() }
        }
        visualContainer.addView(closeBar, LinearLayout.LayoutParams(-1, dp(44)))
        val renderer = AtlasVisualRenderer(this) { prompt -> handleCommand(prompt) }
        visualContainer.addView(renderer.createView(payload, expanded = true),
            LinearLayout.LayoutParams(-1, 0, 1f))
        visualWorkspaceOpen = true
        atlasTitleView.visibility = View.GONE
        accountStatusText.visibility = View.GONE
        responseText.visibility = View.GONE
        suggestionContainer.visibility = View.GONE
        orbView.visibility = View.VISIBLE
        orbView.layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.END }
        visualContainer.visibility = View.VISIBLE
        statusText.text = "ATLAS • HOLOGRAPHIC WORKSPACE"
    }

    private fun closeVisualWorkspace() {
        visualWorkspaceOpen = false
        visualContainer.removeAllViews()
        visualContainer.visibility = View.GONE
        atlasTitleView.visibility = View.VISIBLE
        accountStatusText.visibility = View.VISIBLE
        responseText.visibility = View.VISIBLE
        orbView.visibility = View.VISIBLE
        orbView.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        )
        suggestionContainer.visibility = if (pendingSuggestions.isNotEmpty()) View.VISIBLE else View.GONE
        statusText.text = "ATLAS • ONLINE"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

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
                val cognition = json.optJSONObject("cognition")
                val plan = cognition?.optJSONArray("plan")
                val displayPlan = cognition?.optBoolean("displayPlan", false) == true &&
                    plan != null && plan.length() >= 2
                val displayReply = if (displayPlan) {
                    val goal = cognition?.optString("goal", "").orEmpty().trim()
                    val planText = buildString {
                        append("\\n\\nATLAS ACTION PLAN")
                        if (goal.isNotBlank()) append("\\n").append(goal)
                        for (index in 0 until minOf(plan!!.length(), 5)) {
                            val step = plan.optString(index).trim()
                            if (step.isNotBlank()) append("\\n").append(index + 1).append(". ").append(step)
                        }
                    }
                    reply + planText
                } else reply
                val visualPayload = json.optJSONObject("visual")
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

                syncCompletedTurnToCloud(message, reply)

                runOnUiThread {
                    showSuggestions(suggestions)
                    responseText.text = displayReply
                    if (visualPayload != null) showVisualResult(visualPayload)
                    else if (visualWorkspaceOpen) closeVisualWorkspace()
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
            try { speechRecognizer?.cancel() } catch (_: Exception) {}
            mainHandler.removeCallbacks(restartStopListener)
            stopListenerRestartPending = false
            destroyStopCommandListener()
            isAtlasSpeaking = false
            orbView.setSpeaking(false)
            // Natural voice is an opt-in service. Local Android speech remains the fallback.
            val session = currentSession
            val enabled = getSharedPreferences("atlas_voice_preferences", MODE_PRIVATE)
                .getBoolean("natural_voice_enabled", false)
            if (enabled && session != null) {
                val requestId = ++voiceRequestId
                thread {
                    val played = try { playNaturalVoice(message, session, requestId) } catch (_: Exception) { false }
                    if (!played && requestId == voiceRequestId && !isFinishing) runOnUiThread { speakLocally(message) }
                }
            } else {
                speakLocally(message)
            }
        }
    }

    private fun speakLocally(message: String) {
        if (!ttsReady || isFinishing) return
        val result = textToSpeech.speak(message, TextToSpeech.QUEUE_FLUSH, null, "ATLAS_RESPONSE")
        if (result == TextToSpeech.ERROR) {
            statusText.text = "ATLAS • TTS ERROR"
            isAtlasSpeaking = false
            orbView.setSpeaking(false)
            restartListening()
        } else {
            statusText.text = "ATLAS • PREPARING VOICE"
        }
    }

    private fun playNaturalVoice(message: String, session: AtlasSession, requestId: Long): Boolean {
        // Endpoint returns WAV audio. Chunks keep requests small and allow a local fallback.
        val chunks = message.split(Regex("(?<=[.!?])\\s+")).flatMap { sentence ->
            if (sentence.length <= 180) listOf(sentence) else sentence.chunked(180)
        }.filter { it.isNotBlank() }.take(12)
        if (chunks.isEmpty()) return false
        val audioFiles = mutableListOf<java.io.File>()
        try {
            for (chunk in chunks) {
                val connection = (URL("https://atlas-wake.vercel.app/api/speech").openConnection() as HttpURLConnection)
                try {
                    connection.requestMethod = "POST"
                    connection.connectTimeout = 10000
                    connection.readTimeout = 25000
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
                    val body = JSONObject().put("input", chunk).put("voice", "troy")
                    connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                    if (connection.responseCode !in 200..299) return false
                    val file = java.io.File.createTempFile("atlas-voice-", ".wav", cacheDir)
                    connection.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                    audioFiles.add(file)
                } finally { connection.disconnect() }
            }
            for (file in audioFiles) {
                if (isFinishing || Thread.currentThread().isInterrupted || requestId != voiceRequestId) return false
                val player = android.media.MediaPlayer()
                try {
                    val latch = java.util.concurrent.CountDownLatch(1)
                    var failed = false
                    runOnUiThread {
                        try {
                            if (requestId != voiceRequestId || isFinishing) { failed = true; latch.countDown(); return@runOnUiThread }
                            activeMediaPlayer = player
                            player.setDataSource(file.absolutePath)
                            player.setOnPreparedListener {
                                isAtlasSpeaking = true
                                statusText.text = "ATLAS • SPEAKING"
                                orbView.setSpeaking(true)
                                startStopCommandListener()
                                it.start()
                            }
                            player.setOnCompletionListener {
                                isAtlasSpeaking = false
                                orbView.setSpeaking(false)
                                activeMediaPlayer = null
                                latch.countDown()
                            }
                            player.setOnErrorListener { _, _, _ -> failed = true; latch.countDown(); true }
                            player.prepareAsync()
                        } catch (_: Exception) { failed = true; latch.countDown() }
                    }
                    val completed = latch.await(35, java.util.concurrent.TimeUnit.SECONDS)
                    if (!completed || failed || requestId != voiceRequestId) return false
                } finally {
                    try { player.stop() } catch (_: Exception) {}
                    if (activeMediaPlayer === player) activeMediaPlayer = null
                    try { player.release() } catch (_: Exception) {}
                }
            }
            return true
        } finally { audioFiles.forEach { try { it.delete() } catch (_: Exception) {} } }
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
        voiceRequestId++
        try { activeMediaPlayer?.stop() } catch (_: Exception) {}
        try { activeMediaPlayer?.release() } catch (_: Exception) {}
        activeMediaPlayer = null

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
