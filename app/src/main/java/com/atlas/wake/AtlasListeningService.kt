package com.atlas.wake

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.openwakeword.OpenWakeWord

class AtlasListeningService : Service() {

    companion object {
        private const val CHANNEL_ID = "atlas_listening_channel"
        private const val NOTIFICATION_ID = 1001
        private const val TAG = "ATLAS_WAKE"
    }

    private var detector: OpenWakeWord? = null
    private var wakeDetected = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("ATLAS is ready")
            .setContentText("Waiting for the wake phrase.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        startForeground(NOTIFICATION_ID, notification)
        startWakeWordDetection()

        return START_STICKY
    }

    private fun startWakeWordDetection() {
        if (detector != null) return

        wakeDetected = false

        try {
            detector = OpenWakeWord.Builder(this)
                .setModel(OpenWakeWord.BuiltInModel.HEY_JARVIS)
                .setThreshold(0.5f)
                .build()

            detector?.start { score ->
                if (score >= 0.5f && !wakeDetected) {
                    wakeDetected = true

                    Log.d(TAG, "Wake phrase detected.")

                    detector?.stop()
                    detector?.release()
                    detector = null

                    val launchIntent =
                        Intent(this, MainActivity::class.java).apply {
                            action = "com.atlas.wake.WAKE_DETECTED"
                            addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                            )
                        }

                    startActivity(launchIntent)
                }
            }

            Log.d(TAG, "Wake-word detector started.")

        } catch (e: Exception) {
            Log.e(TAG, "Could not start wake-word detector.", e)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ATLAS Background Listening",
                NotificationManager.IMPORTANCE_LOW
            )

            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        detector?.stop()
        detector?.release()
        detector = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
