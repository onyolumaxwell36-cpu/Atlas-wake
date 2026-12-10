
package com.atlas.wake

import android.Manifest
import android.app.AlertDialog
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
import android.widget.FrameLayout
import android.widget.EditText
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private lateinit var statusText: TextView
    private lateinit var responseText: TextView
    private lateinit var orbView: AtlasOrbView
    private lateinit var suggestionContainer: LinearLayout
    private lateinit var visualContainer: LinearLayout
    private lateinit var visualStage: FrameLayout
    private lateinit var mainColumn: LinearLayout
    private var visualOpen = false
    private var activeVisualPayload: JSONObject? = null
    private var active3DViewer: Atlas3DViewer? = null
    private var visualVoiceIndex = 0
    private var lastVisualVoiceText = ""
    private var pendingSuggestions: List<String> = emptyList()

    // The owner chooses this during first-run setup. It is stored locally
    // so each ATLAS installation can use its owner's preferred form of address.
    private val ownerPreferences by lazy {
        getSharedPreferences("atlas_owner_profile", MODE_PRIVATE)
    }
    private var ownerTitle: String = ""
    private var ownerSetupDialogVisible = false

    private lateinit var accountStatusText: TextView
    private val sessionStore by lazy { AtlasSessionStore(this) }
    @Volatile private var currentSession: AtlasSession? = null

    @Volatile private var cloudConversationId: String? = null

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

    private var speechRecognizer: SpeechRecognizer? = null
    private var stopSpeechRecognizer: SpeechRecognizer? = null
    private lateinit var textToSpeech: TextToSpeech

    private var ttsReady = false
    private var isAtlasSpeaking = false
    private var restartingListening = false
    private var stopListenerRestartPending = false
    private var activityInBackground = false

    private val mainHandler = Handler(Looper.getMainLooper())

    private var ttsInitializationCompleted = false

    // Never leave the startup screen waiting indefinitely if Android's TTS
    // service fails to send its initialization callback.
    private val ttsStartupTimeout = Runnable {
        if (!ttsInitializationCompleted && !isFinishing) {
            statusText.text = "ATLAS • VOICE STARTUP TIMEOUT"
            responseText.text =
                "ATLAS is still starting its voice engine. You can retry by closing and reopening the app. If this continues, check Google Speech Services."
        }
    }

    private val conversation = mutableListOf<ChatMessage>()

    // Keep chat on Production: the Groq secret is configured there.
    // Explicit visual requests are handled locally as a reliable fallback.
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
        mainHandler.postDelayed(ttsStartupTimeout, 12_000L)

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

        val root = FrameLayout(this).apply {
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

        mainColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        root.addView(mainColumn, FrameLayout.LayoutParams(-1, -1))

        val title = TextView(this).apply {
            text = "ATLAS"
            textSize = 27f
            setTextColor(Color.rgb(0, 255, 132))
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = 0.18f
        }
        mainColumn.addView(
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
        mainColumn.addView(
            statusText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(28)
            )
        )

        accountStatusText = TextView(this).apply {
            text = "ACCOUNT • NOT SIGNED IN  |  TAP TO SIGN IN"
            textSize = 9f
            setTextColor(Color.rgb(0, 190, 125))
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(5))
            isClickable = true
            isFocusable = true
            setOnClickListener { showAccountDialog() }
        }
        mainColumn.addView(accountStatusText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(24)
        ))

        visualStage = FrameLayout(this)
        mainColumn.addView(visualStage, LinearLayout.LayoutParams(-1, 0, 1f))

        orbView = AtlasOrbView(this).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { if (visualOpen) closeVisualWorkspace() }
        }
        visualStage.addView(orbView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

        visualContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        visualStage.addView(visualContainer, FrameLayout.LayoutParams(-1, -1))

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
        mainColumn.addView(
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
        mainColumn.addView(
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
                        } else if (isAddressedCommand(heard)) {
                            interruptSpeechAndHandle(heard)
                        } else {
                            // Ignore recognition of ATLAS's own spoken audio. Only
                            // interrupt for a direct wake-name address or stop phrase.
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

    private fun isAddressedCommand(heard: String): Boolean {
        val normalized = heard.lowercase(Locale.US)
            .replace(Regex("[^a-z ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return normalized.startsWith("atlas ") || normalized == "atlas" ||
            normalized.startsWith("hey atlas ") || normalized == "hey atlas"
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

    private fun interruptSpeechAndHandle(command: String) {
        if (!isAtlasSpeaking || command.isBlank()) return
        isAtlasSpeaking = false
        mainHandler.removeCallbacks(restartStopListener)
        stopListenerRestartPending = false
        textToSpeech.stop()
        destroyStopCommandListener()
        orbView.setSpeaking(false)
        statusText.text = "ATLAS • HEARD YOU"
        handleCommand(command)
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

        if (clean in setOf("close visual", "close the visual", "close chart", "close workspace", "close the workspace", "return to chat", "return to atlas", "back to atlas", "show orb", "hide visual")) {
            closeVisualWorkspace()
            speak("Returning to ATLAS.")
            return
        }

        if (handleVisualVoiceCommand(clean)) return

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

        if ((clean.contains("shoe") || clean.contains("boot") || clean.contains("sneaker")) &&
            (clean.contains("show") || clean.contains("display") || clean.contains("see") ||
             clean.contains("sample") || clean.contains("find") || clean.contains("sell"))) {
            showSampleProducts("shoes")
            return
        }

        askAtlas(command)
    }

    private fun showSampleProducts(query: String) {
        // Keep the sample catalogue local: a preview deployment or network
        // hiccup must never prevent the native gallery from opening.
        val products = JSONArray().apply {
            put(JSONObject().apply {
                put("name", "Red Street Runner")
                put("category", "Sample sneaker")
                put("description", "A bold low-top sneaker concept with a bright red finish.")
                put("image", "https://images.unsplash.com/photo-1542291026-7eec264c27ff?w=900&auto=format&fit=crop&q=85")
                put("gallery", JSONArray().put("https://images.unsplash.com/photo-1542291026-7eec264c27ff?w=1200&auto=format&fit=crop&q=90").put("https://images.unsplash.com/photo-1495555961986-6d4c1ecb7be3?w=1200&auto=format&fit=crop&q=85"))
            })
            put(JSONObject().apply {
                put("name", "White Everyday Trainer")
                put("category", "Sample sneaker")
                put("description", "A clean everyday trainer concept in a light neutral colourway.")
                put("image", "https://images.unsplash.com/photo-1600185365483-26d7a4cc7519?w=900&auto=format&fit=crop&q=85")
                put("gallery", JSONArray().put("https://images.unsplash.com/photo-1600185365483-26d7a4cc7519?w=1200&auto=format&fit=crop&q=90").put("https://images.unsplash.com/photo-1549298916-b41d501d3772?w=1200&auto=format&fit=crop&q=85"))
            })
            put(JSONObject().apply {
                put("name", "Classic Sport Low")
                put("category", "Sample sneaker")
                put("description", "A sporty low-profile shoe concept for casual outfits.")
                put("image", "https://images.unsplash.com/photo-1549298916-b41d501d3772?w=900&auto=format&fit=crop&q=85")
                put("gallery", JSONArray().put("https://images.unsplash.com/photo-1549298916-b41d501d3772?w=1200&auto=format&fit=crop&q=90").put("https://images.unsplash.com/photo-1495555961986-6d4c1ecb7be3?w=1200&auto=format&fit=crop&q=85"))
            })
            put(JSONObject().apply {
                put("name", "Casual Runner")
                put("category", "Sample sneaker")
                put("description", "A versatile running-inspired shoe concept.")
                put("image", "https://images.unsplash.com/photo-1495555961986-6d4c1ecb7be3?w=900&auto=format&fit=crop&q=85")
                put("gallery", JSONArray().put("https://images.unsplash.com/photo-1495555961986-6d4c1ecb7be3?w=1200&auto=format&fit=crop&q=90").put("https://images.unsplash.com/photo-1600185365483-26d7a4cc7519?w=1200&auto=format&fit=crop&q=85"))
            })
        }
        runOnUiThread {
            visualContainer.removeAllViews()
            val gallery = AtlasProductShowcase(this@MainActivity)
            visualContainer.addView(
                gallery.createView(products),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            )
            responseText.text = "Sample shoe catalogue • ${products.length()} items"
            statusText.text = "ATLAS • PRODUCT GALLERY READY"
            suggestionContainer.visibility = View.GONE
            visualContainer.visibility = View.VISIBLE
            orbView.visibility = View.GONE
            speak("I have displayed ${products.length()} sample shoes. Tap any shoe to inspect it.")
        }
    }

    /**
     * Builds a safe, useful visual locally when the AI response has no
     * structured visual payload. This keeps explicit display requests from
     * degrading into speech-only answers.
     */

    private fun searchAndDisplayVisual(message: String, fallback: JSONObject) {
        runOnUiThread {
            statusText.text = "ATLAS • FINDING VISUAL REFERENCES"
            responseText.text = "Searching for actual illustrations and reference images..."
        }
        thread {
            val imageQuery = if (message.contains(Regex("\\bheart\\b", RegexOption.IGNORE_CASE))) {
                "human heart anatomy labelled diagram four chambers aorta pulmonary artery pulmonary veins"
            } else {
                message
            }
            val imagePayload = AtlasVisualSearch.search(imageQuery)
            val displayed = imagePayload ?: fallback
            val reply = if (imagePayload != null) {
                "I found reference images for your topic. Tap an image to inspect it or open its source."
            } else {
                "I couldn't find a suitable reference image right now, so I displayed the available topic schematic instead."
            }

            synchronized(conversation) {
                conversation.add(ChatMessage("user", message))
                conversation.add(ChatMessage("assistant", reply))
                while (conversation.size > 20) conversation.removeAt(0)
            }
            syncCompletedTurnToCloud(message, reply)

            runOnUiThread {
                responseText.text = reply
                statusText.text = if (imagePayload != null) "ATLAS • VISUAL GALLERY READY" else "ATLAS • SCHEMATIC FALLBACK"
                showVisualResult(displayed)
                speak(reply)
            }
        }
    }

    private fun createFallbackVisual(command: String): JSONObject? {
        val text = command.lowercase(Locale.ROOT)
        val wantsVisual = listOf("show", "display", "draw", "diagram", "visualize",
            "illustrate", "chart", "graph", "table", "flowchart", "mind map",
            "mindmap", "checklist", "timeline").any { text.contains(it) }
        if (!wantsVisual) return null

        val topic = command
            .replace(Regex("(?i)\\b(please|can you|could you|show me|show|display|draw|make|create|give me|a|an|the|diagram|chart|graph|table|flowchart|mind map|mindmap|visualize|illustrate)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim()
            .take(70).ifBlank { "Topic overview" }

        val payload = JSONObject().put("mode", "workspace")
            .put("title", topic.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() })
            .put("subtitle", "Concept illustration • Tap a node to explore")

        fun nodes(vararg values: Pair<String, String>) {
            payload.put("type", "diagram")
            payload.put("nodes", JSONArray().apply {
                values.forEach { (label, description) ->
                    put(JSONObject().put("label", label).put("description", description))
                }
            })
        }

        when {
            text.contains("water cycle") -> nodes(
                "Evaporation" to "Heat from the Sun changes liquid water into water vapour.",
                "Condensation" to "Water vapour cools and forms tiny droplets in clouds.",
                "Precipitation" to "Water falls from clouds as rain, snow or hail.",
                "Collection" to "Water gathers in rivers, lakes and oceans, and the cycle continues."
            )
            text.contains("photosynthesis") -> nodes(
                "Sunlight" to "Leaves capture light energy.",
                "Water" to "Roots absorb water from the soil.",
                "Carbon dioxide" to "Leaves take in carbon dioxide from the air.",
                "Glucose and oxygen" to "The plant makes glucose and releases oxygen."
            )
            text.contains("plant cell") -> nodes(
                "Cell wall" to "Supports and protects the plant cell.",
                "Cell membrane" to "Controls what enters and leaves the cell.",
                "Cytoplasm" to "Where many cell activities take place.",
                "Nucleus" to "Contains genetic information and directs cell activities.",
                "Chloroplast" to "Contains chlorophyll and captures light for photosynthesis.",
                "Vacuole" to "Stores cell sap and helps maintain cell firmness."
            )
            text.contains("solar system") -> nodes(
                "Sun" to "The star at the centre of our solar system.",
                "Inner planets" to "Mercury, Venus, Earth and Mars.",
                "Asteroid belt" to "A region containing many rocky bodies.",
                "Outer planets" to "Jupiter, Saturn, Uranus and Neptune."
            )
            text.contains("food chain") -> nodes(
                "Sun" to "The main energy source for most food chains.",
                "Producer" to "A plant makes its own food using sunlight.",
                "Primary consumer" to "An herbivore eats the producer.",
                "Secondary consumer" to "A predator eats the primary consumer.",
                "Decomposers" to "Organisms break down remains and recycle nutrients."
            )
            text.contains("heart") -> {
                payload.put("title", "Human Heart — Anatomy and Blood Flow")
                payload.put("subtitle", "Four chambers and the route blood follows through the heart and lungs.")
                nodes(
                    "Superior and inferior vena cava" to "Bring oxygen-poor blood from the body into the right atrium.",
                    "Right atrium" to "Receives oxygen-poor blood returning from the body.",
                    "Tricuspid valve" to "Allows blood to pass from the right atrium into the right ventricle.",
                    "Right ventricle" to "Pumps oxygen-poor blood toward the lungs.",
                    "Pulmonary artery" to "Carries blood from the right ventricle to the lungs.",
                    "Lungs" to "Blood releases carbon dioxide and receives oxygen.",
                    "Pulmonary veins" to "Return oxygen-rich blood from the lungs to the left atrium.",
                    "Left atrium" to "Receives oxygen-rich blood from the lungs.",
                    "Mitral valve" to "Allows blood to pass into the left ventricle.",
                    "Left ventricle" to "Pumps oxygen-rich blood out to the body.",
                    "Aorta" to "Carries oxygen-rich blood from the left ventricle to the body."
                )
            }
            text.contains("computer") -> nodes(
                "Input" to "Keyboard, mouse or another device sends data into the computer.",
                "Processing" to "The CPU follows instructions and processes data.",
                "Storage" to "Memory and drives hold data and instructions.",
                "Output" to "The screen, speakers or printer present results."
            )
            text.contains("life cycle") || text.contains("butterfly") -> nodes(
                "Egg" to "The life cycle begins as an egg.",
                "Larva" to "The young organism grows and feeds.",
                "Pupa" to "The organism changes during a protected stage.",
                "Adult" to "The adult emerges and can reproduce."
            )
            text.contains("chart") || text.contains("graph") -> {
                payload.put("type", "cards")
                payload.put("title", "A chart needs data")
                payload.put("subtitle", "No numbers were supplied, so ATLAS has not invented a dataset.")
                payload.put("items", JSONArray()
                    .put(JSONObject().put("title", "Add categories").put("description", "Provide the names for the horizontal axis."))
                    .put(JSONObject().put("title", "Add values").put("description", "Provide a number for each category."))
                    .put(JSONObject().put("title", "Choose a chart").put("description", "ATLAS can then plot and compare your real values.")))
            }
            text.contains("table") || text.contains("compare") -> {
                payload.put("type", "cards")
                payload.put("title", "Comparison workspace")
                payload.put("subtitle", "Tell ATLAS the items or facts to compare, and it can organize them without inventing details.")
                payload.put("items", JSONArray()
                    .put(JSONObject().put("title", "First item").put("description", "The first subject you want compared."))
                    .put(JSONObject().put("title", "Second item").put("description", "The second subject you want compared."))
                    .put(JSONObject().put("title", "Comparison points").put("description", "The features or measurements to compare.")))
            }
            else -> nodes(
                topic.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() } to "The main subject being explored.",
                "Key parts" to "Identify the important components, features or stages of this subject.",
                "How they connect" to "Show how the components relate and influence one another.",
                "Outcome or purpose" to "Summarize what the system does or why the topic matters."
            )
        }
        return payload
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

    private fun searchAndDisplay3DModel(originalCommand: String, topic: String) {
        runOnUiThread {
            statusText.text = "ATLAS • SEARCHING 3D LIBRARY"
            responseText.text = "Searching for a suitable 3D model..."
        }
        thread {
            val catalogueModel = Atlas3DModelSearch.search(topic)
            var displayedPayload = catalogueModel
            var reply = ""

            if (catalogueModel != null) {
                reply = "I found a 3D model of ${catalogueModel.optString("title", topic)}. Drag it to rotate and pinch to zoom."
            } else {
                val imagePayload = AtlasVisualSearch.search(topic)
                val images = imagePayload?.optJSONArray("images")
                val firstImage = images?.optJSONObject(0)?.optString("image").orEmpty()
                val session = currentSession

                if (firstImage.startsWith("https://") && session != null) {
                    runOnUiThread {
                        statusText.text = "ATLAS • CONVERTING IMAGE TO 3D"
                        responseText.text = "Creating a textured 3D model. This can take a few minutes."
                    }
                    try {
                        val generated = AtlasImageTo3D.generate(session, firstImage)
                        if (generated.modelUrl != null) {
                            displayedPayload = JSONObject()
                                .put("mode", "workspace")
                                .put("type", "model3d")
                                .put("title", topic.replaceFirstChar { it.uppercase(Locale.ROOT) })
                                .put("subtitle", "AI-generated from a reference image • Drag to rotate • Pinch to zoom")
                                .put("modelUrl", generated.modelUrl)
                                .put("sourceUrl", firstImage)
                            reply = "I've converted a reference image of $topic into an interactive 3D model. You can rotate and zoom it."
                        } else {
                            displayedPayload = imagePayload
                            reply = "I found a reference image, but 3D conversion could not finish: ${generated.message} I've displayed the image instead."
                        }
                    } catch (error: Exception) {
                        displayedPayload = imagePayload
                        reply = "I found a reference image, but 3D conversion was unavailable: ${error.message ?: "Please try again later."} I've displayed the image instead."
                    }
                } else {
                    displayedPayload = imagePayload ?: createFallbackVisual(originalCommand) ?: JSONObject()
                        .put("mode", "workspace")
                        .put("type", "cards")
                        .put("title", topic.replaceFirstChar { it.uppercase(Locale.ROOT) })
                        .put("subtitle", "No compatible 3D model or reference image was found.")
                        .put("items", JSONArray().put(JSONObject()
                            .put("title", "3D model unavailable")
                            .put("description", "ATLAS could not find a compatible model for this subject. Try a more specific object name.")))
                    reply = if (session == null && imagePayload != null) {
                        "I found a reference image. Sign in to your ATLAS account to use the image-to-3D conversion service."
                    } else if (imagePayload != null) {
                        "I couldn't find a compatible 3D model, so I displayed reference images instead."
                    } else {
                        "I couldn't find a compatible 3D model for that subject. I've shown an alternative visual where possible."
                    }
                }
            }

            synchronized(conversation) {
                conversation.add(ChatMessage("user", originalCommand))
                conversation.add(ChatMessage("assistant", reply))
                while (conversation.size > 20) conversation.removeAt(0)
            }
            syncCompletedTurnToCloud(originalCommand, reply)

            runOnUiThread {
                statusText.text = if (displayedPayload?.optString("type") == "model3d") "ATLAS • 3D MODEL READY" else "ATLAS • VISUAL FALLBACK"
                showVisualResult(displayedPayload)
                speak(reply)
            }
        }
    }

    private fun askAtlas(message: String) {
        val normalizedVisualCommand = message.lowercase(Locale.US)
        val asksFor3D = normalizedVisualCommand.contains(
            Regex("\\b(3d|three[- ]dimensional|holographic|hologram)\\b")
        )
        val isStructuredVisual = normalizedVisualCommand.contains(
            Regex("\\b(diagram|chart|graph|table|flowchart|mind[ -]?map|infographic|map|timeline|checklist|process|steps|cycle|workflow|lesson|concept map)\\b")
        )
        val asksForObjectImage = !isStructuredVisual && normalizedVisualCommand.contains(
            Regex("\\b(show|display|find|picture|photo|image|render|project)\\b")
        ) && (
            normalizedVisualCommand.contains(Regex("\\b(3d|three[- ]dimensional|holographic|hologram|picture|photo|image)\\b")) ||
            normalizedVisualCommand.contains(Regex("\\b(show|display|render|project)\\s+(me\\s+)?(the\\s+|a\\s+|an\\s+)?[a-z0-9][a-z0-9 -]{1,55}\\b"))
        )

        // Structured learning visuals stay in their native 2D renderer unless
        // the user explicitly asks for a 3D/holographic representation.
        if (asksFor3D || asksForObjectImage) {
            val topic = Atlas3DModelSearch.extractTopic(message)
            searchAndDisplay3DModel(message, topic)
            return
        }

        // Explicit visual requests first try to retrieve real reference images.
        // Existing native diagrams remain available as a fallback when search has no match.
        val localVisual = createFallbackVisual(message)
        if (localVisual != null) {
            searchAndDisplayVisual(message, localVisual)
            return
        }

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
                val visualPayload = json.optJSONObject("visual")
                    ?: buildCognitionPlanVisual(cognition)
                    ?: createFallbackVisual(message)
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
                    showVisualResult(visualPayload)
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

    /**
     * Turns the agent's concise plan into a native checklist workspace.
     * This displays only user-facing actions, never private model reasoning.
     */
    private fun buildCognitionPlanVisual(cognition: JSONObject?): JSONObject? {
        if (cognition == null || !cognition.optBoolean("displayPlan", false)) return null
        val plan = cognition.optJSONArray("plan") ?: return null
        if (plan.length() < 2) return null

        val items = JSONArray()
        for (index in 0 until minOf(plan.length(), 5)) {
            val step = plan.optString(index).trim()
            if (step.isNotBlank()) {
                items.put(JSONObject()
                    .put("title", "STEP ${index + 1}")
                    .put("description", step)
                    .put("status", "Ready"))
            }
        }
        if (items.length() < 2) return null

        val goal = cognition.optString("goal").trim()
        return JSONObject()
            .put("mode", "workspace")
            .put("type", "checklist")
            .put("title", "ATLAS ACTION PLAN")
            .put("subtitle", goal.ifBlank { "A practical plan generated from your request." })
            .put("items", items)
    }

    private fun hasRenderableVisual(payload: JSONObject): Boolean {
        return when (payload.optString("type")) {
            "matrix" -> (payload.optJSONArray("rows")?.length() ?: 0) > 0
            "table" -> (payload.optJSONArray("headers")?.length() ?: 0) > 0 && (payload.optJSONArray("rows")?.length() ?: 0) > 0
            "chart" -> (payload.optJSONArray("labels")?.length() ?: 0) > 0 && (payload.optJSONArray("values")?.length() ?: 0) > 0
            "diagram" -> (payload.optJSONArray("nodes")?.length() ?: 0) > 0
            "imagegallery" -> (payload.optJSONArray("images")?.length() ?: 0) > 0
            "model3d" -> payload.optString("modelUrl").startsWith("https://")
            else -> (payload.optJSONArray("items")?.length() ?: 0) > 0
        }
    }

    private fun showVisualResult(payload: JSONObject?) {
        activeVisualPayload = payload
        visualVoiceIndex = 0
        lastVisualVoiceText = ""
        visualContainer.removeAllViews()
        if (payload == null || !hasRenderableVisual(payload)) {
            closeVisualWorkspace()
            return
        }
        val renderer = AtlasVisualRenderer(this, { selectedPrompt -> handleCommand(selectedPrompt) }) { viewer ->
            active3DViewer = viewer
        }
        val closeBar = TextView(this).apply {
            text = "‹  CLOSE VISUAL  •  RETURN TO ATLAS"
            textSize = 11f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Color.rgb(0, 245, 145))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply { setColor(Color.rgb(4, 34, 25)); cornerRadius = dp(12).toFloat(); setStroke(dp(1), Color.rgb(0, 150, 92)) }
            isClickable = true
            isFocusable = true
            setOnClickListener { closeVisualWorkspace() }
        }
        visualContainer.addView(closeBar, LinearLayout.LayoutParams(-1, dp(44)))
        visualContainer.addView(renderer.createView(payload, expanded = true), LinearLayout.LayoutParams(-1, 0, 1f))

        // Transform the conversation canvas into a full-screen visual workspace.
        // The orb becomes a persistent side dock instead of covering the projection.
        android.transition.TransitionManager.beginDelayedTransition(mainColumn)
        setConversationChromeVisible(false)
        visualOpen = true
        visualContainer.visibility = View.VISIBLE
        visualContainer.layoutParams = FrameLayout.LayoutParams(-1, -1).apply {
            marginEnd = dp(84)
        }
        orbView.visibility = View.VISIBLE
        orbView.layoutParams = FrameLayout.LayoutParams(dp(72), dp(72),
            Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = dp(5) }
        visualContainer.bringToFront()
        orbView.bringToFront()
        orbView.setOnClickListener { closeVisualWorkspace() }
        orbView.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260L).start()
    }


    // Voice-first controls for the currently displayed visual.
    private fun visualVoiceItems(payload: JSONObject): List<String> {
        return when (payload.optString("type").lowercase(Locale.US)) {
            "chart" -> {
                val labels = payload.optJSONArray("labels") ?: JSONArray()
                val values = payload.optJSONArray("values") ?: JSONArray()
                (0 until minOf(labels.length(), values.length(), 20)).map { i ->
                    "${labels.optString(i)}: ${values.optString(i)}"
                }
            }
            "model3d" -> listOf("Interactive 3D model. Drag to rotate and pinch to zoom.")
            "imagegallery" -> {
                val images = payload.optJSONArray("images") ?: JSONArray()
                (0 until minOf(images.length(), 20)).map { i ->
                    val image = images.optJSONObject(i) ?: JSONObject()
                    val title = image.optString("title", "Reference image " + (i + 1))
                    val description = image.optString("description")
                    if (description.isBlank()) title else title + ". " + description
                }
            }
            "diagram" -> {
                val nodes = payload.optJSONArray("nodes") ?: JSONArray()
                (0 until minOf(nodes.length(), 20)).map { i ->
                    val node = nodes.optJSONObject(i) ?: JSONObject()
                    val label = node.optString("label", "Concept ${i + 1}")
                    val description = node.optString("description")
                    if (description.isBlank()) label else "$label. $description"
                }
            }
            "table", "matrix" -> {
                val rows = payload.optJSONArray("rows") ?: JSONArray()
                (0 until minOf(rows.length(), 20)).map { i ->
                    val row = rows.optJSONArray(i)
                    if (row != null) (0 until minOf(row.length(), 8)).joinToString(", ") { j -> row.optString(j) }
                    else rows.optString(i)
                }
            }
            else -> {
                val items = payload.optJSONArray("items") ?: JSONArray()
                (0 until minOf(items.length(), 20)).map { i ->
                    val item = items.optJSONObject(i) ?: JSONObject()
                    val title = item.optString("title", "Item ${i + 1}")
                    val value = item.optString("value")
                    val description = item.optString("description")
                    listOf(title, value, description).filter { it.isNotBlank() }.joinToString(". ")
                }
            }
        }
    }

    private fun handleVisualVoiceCommand(command: String): Boolean {
        if (!visualOpen) return false
        val payload = activeVisualPayload ?: return false
        val normalized = command.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        active3DViewer?.handleVoiceCommand(normalized)?.let { response ->
            speak(response)
            return true
        }

        val items = visualVoiceItems(payload)
        if (items.isEmpty()) return false

        if (normalized in setOf("read visual", "read this visual", "read the visual", "describe visual",
                "describe this visual", "explain visual", "explain this visual", "read chart", "describe chart")) {
            val title = payload.optString("title", "this visual")
            visualVoiceIndex = 0
            val overview = payload.optString("subtitle").takeIf { it.isNotBlank() }
            speak(buildString {
                append(title).append(". ")
                if (overview != null) append(overview).append(". ")
                append("There are ").append(items.size).append(" entries. ")
                append(items.take(3).joinToString(". "))
                if (items.size > 3) append(". Say next item to continue.")
            })
            return true
        }

        if (normalized in setOf("next", "next item", "read next", "next entry", "continue reading")) {
            visualVoiceIndex = (visualVoiceIndex + 1).coerceAtMost(items.lastIndex)
            lastVisualVoiceText = items[visualVoiceIndex]
            speak("Item ${visualVoiceIndex + 1} of ${items.size}. ${lastVisualVoiceText}")
            return true
        }
        if (normalized in setOf("previous", "previous item", "go back", "read previous")) {
            visualVoiceIndex = (visualVoiceIndex - 1).coerceAtLeast(0)
            lastVisualVoiceText = items[visualVoiceIndex]
            speak("Item ${visualVoiceIndex + 1} of ${items.size}. ${lastVisualVoiceText}")
            return true
        }
        if (normalized in setOf("repeat", "repeat that", "read that again")) {
            speak(lastVisualVoiceText.ifBlank { items[visualVoiceIndex.coerceIn(items.indices)] })
            return true
        }
        val numberWords = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
            "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10)
        val match = Regex("^(?:read |explain |open )?(?:item |entry |number )?(\\d+|one|two|three|four|five|six|seven|eight|nine|ten)$").matchEntire(normalized)
        val requested = match?.groupValues?.get(1)?.let { it.toIntOrNull() ?: numberWords[it] }
        if (requested != null && requested in 1..items.size) {
            visualVoiceIndex = requested - 1
            lastVisualVoiceText = items[visualVoiceIndex]
            speak("Item $requested of ${items.size}. ${lastVisualVoiceText}")
            return true
        }
        return false
    }

    private fun closeVisualWorkspace() {
        if (!::visualContainer.isInitialized || !::orbView.isInitialized) return
        visualOpen = false
        activeVisualPayload = null
        active3DViewer = null
        visualVoiceIndex = 0
        lastVisualVoiceText = ""
        android.transition.TransitionManager.beginDelayedTransition(mainColumn)
        visualContainer.visibility = View.GONE
        visualContainer.removeAllViews()
        visualContainer.layoutParams = FrameLayout.LayoutParams(-1, -1)
        orbView.visibility = View.VISIBLE
        orbView.setOnClickListener(null)
        orbView.layoutParams = FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
        orbView.alpha = 1f
        orbView.scaleX = 1f
        orbView.scaleY = 1f
        setConversationChromeVisible(true)
        orbView.bringToFront()
    }

    private fun setConversationChromeVisible(visible: Boolean) {
        if (!::mainColumn.isInitialized) return
        // createInterface adds: title, status, account, visual stage, response, suggestions.
        listOf(0, 1, 2, 4).forEach { index ->
            mainColumn.getChildAt(index)?.visibility = if (visible) View.VISIBLE else View.GONE
        }
        suggestionContainer.visibility =
            if (visible && pendingSuggestions.isNotEmpty()) View.VISIBLE else View.GONE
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
        saveOwnerTitleToCloud(ownerTitle)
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
        ttsInitializationCompleted = true
        mainHandler.removeCallbacks(ttsStartupTimeout)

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
