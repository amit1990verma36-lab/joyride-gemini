package inc.`fun`.joyride.gemini

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.R
import inc.`fun`.joyride.SessionLimit
import inc.`fun`.joyride.StartWidget
import inc.`fun`.joyride.skydive.SkydiveWindows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GeminiForeground : Service() {
    companion object {
        private val current = MutableStateFlow<GeminiForeground?>(null)
        val session = current.asStateFlow()
        val active get() = current.value
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    var muted = false
        private set
    private val deadline = Runnable {
        MainActivity.update("Gemini session limit reached")
        end()
    }
    private var listeningForLock = false
    private val locked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) end()
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            end()
            return START_NOT_STICKY
        }
        if (active != null) return START_NOT_STICKY
        current.value = this

        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel(
            "gemini-session", getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, javaClass).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "gemini-session")
            .setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle("Gemini Joyride active")
            .setContentText("Tap to stop voice control")
            .setContentIntent(stop)
            .setOngoing(true)
            .build()
        startForeground(2, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        registerReceiver(locked, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        listeningForLock = true
        main.postDelayed(deadline, SessionLimit(this).timeoutMs)
        StartWidget.refresh(this)
        startListening()
        MainActivity.update("Listening")
        return START_NOT_STICKY
    }

    private fun startListening() {
        if (muted || active !== this) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Android speech recognition is unavailable.", Toast.LENGTH_LONG).show()
            end()
            return
        }
        recognizer?.destroy()
        val speech = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = speech
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) {
                MainActivity.update("Listening")
            }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onError(error: Int) {
                if (active === this@GeminiForeground && !muted)
                    main.postDelayed({ startListening() }, 750)
            }
            override fun onEvent(eventType: Int, params: android.os.Bundle?) = Unit
            override fun onPartialResults(partialResults: android.os.Bundle?) = Unit
            override fun onResults(results: android.os.Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (text.isNotEmpty() && !muted) process(text)
                else if (active === this@GeminiForeground && !muted)
                    main.postDelayed({ startListening() }, 300)
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        speech.startListening(intent)
    }

    fun mute(value: Boolean) {
        if (active !== this || muted == value) return
        muted = value
        if (value) {
            recognizer?.cancel()
            MainActivity.update("Microphone muted")
        } else {
            startListening()
        }
    }

    private fun process(command: String) {
        val key = runCatching { GeminiSecrets(this).read() }.getOrElse {
            android.util.Log.w("Joyride", "Could not read Gemini API key", it)
            MainActivity.update("Could not read the saved Gemini API key")
            end()
            return
        }.orEmpty()
        val model = getSharedPreferences("setup", MODE_PRIVATE)
            .getString("gemini_model", "gemini-2.5-flash").orEmpty()
        if (key.isBlank()) {
            MainActivity.update("Gemini API key is missing")
            end()
            return
        }
        MainActivity.update("Thinking")
        scope.launch {
            val result = runCatching {
                val tree = withContext(Dispatchers.Main) { SkydiveWindows.instance?.geminiSnapshot() ?: emptyList() }
                val action = withContext(Dispatchers.IO) { GeminiClient(model, key).execute(command, tree).single() }
                withContext(Dispatchers.Main) { GeminiActionExecutor.apply(action) }
            }
            if (active !== this@GeminiForeground) return@launch
            val failure = result.getOrNull()
            if (result.isFailure) {
                val error = result.exceptionOrNull()
                MainActivity.update(error?.message ?: "Gemini request failed")
            } else if (failure != null) {
                MainActivity.update(failure.message ?: "Action could not be completed")
            } else {
                MainActivity.update("Listening")
            }
            main.postDelayed({ startListening() }, 300)
        }
    }

    fun end() {
        if (active !== this) return
        main.removeCallbacks(deadline)
        unregisterLockReceiver()
        recognizer?.destroy()
        recognizer = null
        SkydiveWindows.instance?.clearGeminiSnapshot()
        current.value = null
        scope.cancel()
        MainActivity.update()
        StartWidget.refresh(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (active === this) {
            main.removeCallbacks(deadline)
            unregisterLockReceiver()
            recognizer?.destroy()
            recognizer = null
            SkydiveWindows.instance?.clearGeminiSnapshot()
            current.value = null
        }
        super.onDestroy()
    }

    private fun unregisterLockReceiver() {
        if (!listeningForLock) return
        unregisterReceiver(locked)
        listeningForLock = false
    }
}
