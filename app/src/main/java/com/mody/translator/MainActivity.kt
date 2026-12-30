package com.mody.translator

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.mody.translator.MicButton.Mode
import java.util.Locale
import kotlin.concurrent.thread

/** One screen: press the microphone and speak, press again to hear it in the other language. */
class MainActivity : Activity() {
    private lateinit var heardView: TextView
    private lateinit var translationView: TextView
    private lateinit var statusView: TextView
    private lateinit var mic: MicButton
    private lateinit var root: LinearLayout
    private lateinit var moon: ImageView
    private lateinit var replay: ImageView
    private lateinit var keyView: TextView
    private lateinit var updateView: TextView

    private lateinit var recorder: Recorder
    private lateinit var audioManager: AudioManager
    private lateinit var focus: AudioFocusRequest
    private lateinit var tts: TextToSpeech
    private var ttsReady = false

    private val main = Handler(Looper.getMainLooper())
    private var job = 0 // Raised to drop the answer of a cancelled request.
    private var reply: Reply? = null
    private var failedAudio: ByteArray? = null
    private var updating = false

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val key get() = prefs.getString("gemini_key", "").orEmpty()

    /** Follows the phone's setting until the moon is pressed for the first time. */
    private var dark: Boolean
        get() {
            val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return prefs.getBoolean("dark", night == Configuration.UI_MODE_NIGHT_YES)
        }
        set(value) = prefs.edit().putBoolean("dark", value).apply()

    private val installResult = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onInstallResult(intent)
    }

    private val meter = object : Runnable {
        override fun run() {
            if (mic.mode != Mode.RECORDING) return
            mic.level = recorder.level()
            main.postDelayed(this, 60)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_MUSIC
        recorder = Recorder(this)
        audioManager = getSystemService(AudioManager::class.java)
        val speech = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(speech)
            .build()
        buildScreen()
        applyColors()
        val filter = IntentFilter(Updater.ACTION_RESULT)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(installResult, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(installResult, filter)
        }
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts.setAudioAttributes(speech)
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = finished(id)
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = finished(id)
            private fun finished(id: String?) {
                main.post { if (mic.mode == Mode.SPEAKING && id == job.toString()) ready() }
            }
        })
        ready()
        if (key.isEmpty()) askForKey()
    }

    override fun onStop() {
        // Never keep listening or talking in the background.
        when (mic.mode) {
            Mode.RECORDING -> { recorder.cancel(); ready() }
            Mode.SPEAKING -> { tts.stop(); ready() }
            else -> Unit
        }
        super.onStop()
    }

    override fun onDestroy() {
        job++
        recorder.cancel()
        tts.shutdown()
        unregisterReceiver(installResult)
        super.onDestroy()
    }

    // ---- Flow ----

    private fun onMicPressed() {
        when (mic.mode) {
            Mode.RECORDING -> finishRecording()
            Mode.WORKING -> { job++; ready() }
            Mode.READY, Mode.SPEAKING -> startRecording()
        }
    }

    private fun startRecording() {
        if (key.isEmpty()) return askForKey()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        tts.stop()
        job++
        failedAudio = null
        audioManager.requestAudioFocus(focus)
        try {
            recorder.start(onLimit = { finishRecording() })
        } catch (e: Exception) {
            ready("المايك مش شغال، ممكن برنامج تاني بيستخدمه")
            return
        }
        setMode(Mode.RECORDING, "بسمعك… دوس تاني لما تخلص")
        main.post(meter)
    }

    private fun finishRecording() {
        if (mic.mode != Mode.RECORDING) return
        val audio = recorder.finish()
        if (audio == null) ready("التسجيل قصير، جرب تاني") else translate(audio)
    }

    private fun translate(audio: ByteArray) {
        val id = ++job
        val currentKey = key
        failedAudio = null
        setMode(Mode.WORKING, "بترجم…")
        thread {
            val result = runCatching { Gemini.translate(currentKey, audio, Recorder.MIME_TYPE) }
            main.post {
                if (id != job) return@post
                result.onSuccess { r ->
                    if (r == null) {
                        ready("ماسمعتش كلام واضح، جرب تاني")
                    } else {
                        reply = r
                        heardView.text = r.heard
                        translationView.text = r.translation
                        replay.visibility = View.VISIBLE
                        speak()
                    }
                }.onFailure { showFailure(it, audio) }
            }
        }
    }

    private fun showFailure(error: Throwable, audio: ByteArray) {
        val message = when ((error as? TranslateException)?.reason) {
            TranslateException.Reason.OFFLINE -> "مفيش اتصال بالنت"
            TranslateException.Reason.BAD_KEY -> {
                ready("المفتاح مش شغال، راجعه من الإعدادات")
                askForKey()
                return
            }
            TranslateException.Reason.LIMIT -> "وصلت لحد الاستخدام المجاني، استنى دقيقة"
            TranslateException.Reason.BUSY -> "خدمة الترجمة مشغولة"
            else -> "الترجمة مانفعتش (${error.message})"
        }
        ready("$message\nدوس هنا للمحاولة تاني")
        failedAudio = audio
    }

    /** Also works in the middle of a sentence: it starts again from the beginning. */
    private fun speakAgain() {
        if (mic.mode == Mode.READY || mic.mode == Mode.SPEAKING) speak()
    }

    private fun speak() {
        val r = reply ?: return
        if (mic.mode == Mode.RECORDING) return
        val language = if (r.isArabic) Locale("ar") else Locale.US
        if (!ttsReady || tts.setLanguage(language) < TextToSpeech.LANG_AVAILABLE) {
            val name = if (r.isArabic) "العربي" else "الإنجليزي"
            ready("الصوت $name مش متثبت، نزّله من إعدادات تحويل النص إلى كلام")
            return
        }
        audioManager.requestAudioFocus(focus)
        setMode(Mode.SPEAKING, "دوس واتكلم")
        if (tts.speak(r.translation, TextToSpeech.QUEUE_FLUSH, null, job.toString()) != TextToSpeech.SUCCESS) ready()
    }

    private fun ready(message: String = "دوس واتكلم عربي أو English") {
        audioManager.abandonAudioFocusRequest(focus)
        setMode(Mode.READY, message)
    }

    private fun setMode(mode: Mode, message: String) {
        mic.mode = mode
        mic.contentDescription = when (mode) {
            Mode.RECORDING -> "وقف التسجيل وترجم"
            Mode.WORKING -> "إلغاء الترجمة"
            else -> "ابدأ التسجيل"
        }
        statusView.text = message
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (results.isEmpty()) return
        if (results[0] == PackageManager.PERMISSION_GRANTED) {
            startRecording()
        } else if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            // Android will not ask again, so the app's settings page is the only way left.
            dialog()
                .setMessage("البرنامج محتاج إذن المايك عشان يسمعك.")
                .setPositiveButton("افتح الإعدادات") { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                }
                .setNegativeButton("إلغاء", null)
                .show()
        } else {
            ready("لازم توافق على إذن المايك")
        }
    }

    private fun askForKey() {
        val builder = dialog()
        val input = EditText(builder.context).apply {
            hint = "مفتاح Gemini"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            textDirection = View.TEXT_DIRECTION_LTR
            setText(key)
        }
        val holder = LinearLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        builder
            .setTitle("مفتاح Gemini المجاني")
            .setMessage("بيتحفظ على الجهاز ده بس.")
            .setView(holder)
            .setPositiveButton("حفظ") { _, _ ->
                val value = input.text.toString().filter { it.code in 33..126 }
                prefs.edit().putString("gemini_key", value).apply()
            }
            .setNegativeButton("إلغاء", null)
            .setNeutralButton("اعمل مفتاح") { _, _ ->
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))) }
            }
            .show()
    }

    // ---- Update ----

    private fun update() {
        if (updating || mic.mode != Mode.READY) return
        if (!packageManager.canRequestPackageInstalls()) {
            ready("اسمح للبرنامج يثبّت التحديثات، وارجع دوس تحديث")
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", packageName, null)))
            return
        }
        updating = true
        updateView.text = "بدوّر على تحديث…"
        val current = packageManager.getPackageInfo(packageName, 0).longVersionCodeCompat()
        thread {
            val message = try {
                val release = Updater.latest()
                when {
                    release == null -> "مش قادر أوصل لنسخ البرنامج على GitHub"
                    release.version <= current -> "معاك آخر إصدار"
                    else -> {
                        main.post { updateView.text = "بحمّل الإصدار 1.0.${release.version}…" }
                        Updater.install(this, release)
                        null // The system reports the rest to onInstallResult.
                    }
                }
            } catch (e: Exception) {
                "التحديث مانفعش، اتأكد من النت وجرب تاني"
            }
            if (message != null) main.post { updateFinished(message) }
        }
    }

    private fun onInstallResult(intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> updateFinished("اتحدّث")
            PackageInstaller.STATUS_FAILURE_ABORTED -> updateFinished("لغيت التحديث")
            else -> updateFinished("التحديث ماتثبتش")
        }
    }

    private fun updateFinished(message: String) {
        updating = false
        updateView.text = "تحديث"
        if (mic.mode == Mode.READY) ready(message)
    }

    @Suppress("DEPRECATION")
    private fun android.content.pm.PackageInfo.longVersionCodeCompat() =
        if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

    // ---- Screen ----

    private fun applyColors() {
        val night = dark
        val background = Color.parseColor(if (night) "#12201E" else "#F3F7F5")
        val strong = Color.parseColor(if (night) "#F6F1E4" else "#12201E")
        val soft = Color.parseColor(if (night) "#9DB5AF" else "#4F6761")
        root.setBackgroundColor(background)
        window.statusBarColor = background
        window.navigationBarColor = background
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            if (night) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        translationView.setTextColor(strong)
        listOf(heardView, statusView, keyView, updateView).forEach { it.setTextColor(soft) }
        moon.setImageResource(if (night) R.drawable.ic_moon else R.drawable.ic_moon_outline)
        moon.setColorFilter(if (night) Color.parseColor("#F2B84B") else soft)
        replay.setColorFilter(soft)
        moon.contentDescription = if (night) "الوضع الفاتح" else "الوضع الداكن"
    }

    private fun dialog() = AlertDialog.Builder(
        this,
        if (dark) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
    )

    private fun buildScreen() {
        heardView = text(18f)
        translationView = text(32f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(12), 0, 0)
            setOnClickListener { speakAgain() }
        }
        statusView = text(16f).apply {
            minHeight = dp(56)
            setOnClickListener { failedAudio?.let { if (mic.mode == Mode.READY) translate(it) } }
        }
        mic = MicButton(this).apply { setOnClickListener { onMicPressed() } }

        replay = ImageView(this).apply {
            setImageResource(R.drawable.ic_replay)
            contentDescription = "إعادة النطق"
            setPadding(dp(14), dp(14), dp(14), dp(14))
            visibility = View.GONE
            setOnClickListener { speakAgain() }
        }

        val words = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(heardView, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(translationView, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(replay, LinearLayout.LayoutParams(dp(60), dp(60)).apply { topMargin = dp(8) })
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(words)
        }
        keyView = corner("المفتاح") { if (mic.mode == Mode.READY) askForKey() }
        updateView = corner("تحديث") { update() }
        moon = ImageView(this).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { dark = !dark; applyColors() }
        }
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(moon, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(keyView, LinearLayout.LayoutParams(WRAP, WRAP))
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(top, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(mic, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(statusView, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(updateView, LinearLayout.LayoutParams(WRAP, WRAP))
        }
        setContentView(root)
    }

    private fun corner(label: String, action: () -> Unit) = text(14f).apply {
        text = label
        setPadding(dp(12), dp(14), dp(12), dp(14))
        setOnClickListener { action() }
    }

    private fun text(size: Float) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        gravity = Gravity.CENTER
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    }
}
