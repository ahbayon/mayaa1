package com.sathi.app

import android.app.Activity
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var log: TextView
    private lateinit var input: EditText
    private lateinit var key: EditText
    private lateinit var tts: TextToSpeech
    private val history = JSONArray()
    private var busy = false
    private val model = "gemini-flash-latest"
    private val rules = """You are Sathi, a friendly phone assistant. Reply in the user's language.
Answer only with JSON: {"action":"none|open|dial|alarm|search|torch_on|torch_off","arg":"","say":""}
arg: app name for open, phone number for dial, 24h HH:MM for alarm, query for search."""

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val prefs = getSharedPreferences("s", MODE_PRIVATE)
        tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts.language = Locale("bn", "BD") }
        key = EditText(this).apply {
            hint = "Gemini API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("key", ""))
        }
        log = TextView(this).apply { textSize = 17f }
        input = EditText(this).apply { hint = "Likhun..." }
        fun button(label: String, run: () -> Unit) = Button(this).apply { text = label; setOnClickListener { run() } }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(32, 32, 32, 32)
            addView(key)
            addView(ScrollView(context).apply { addView(log) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(input)
            addView(button("Send") { ask(input.text.toString()) })
            addView(button("🎤 Bolun") { listen() })
        })
    }

    private fun listen() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
        try { startActivityForResult(i, 1) } catch (e: Exception) { say("Voice input pawa jacche na") }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { ask(it) }
    }

    private fun turn(role: String, text: String) =
        JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", text)))

    private fun ask(text: String) {
        val k = key.text.toString().trim()
        if (text.isBlank() || busy) return
        if (k.isEmpty()) { say("Age API key din"); return }
        getSharedPreferences("s", MODE_PRIVATE).edit().putString("key", k).apply()
        busy = true
        input.setText("")
        log.append("\nApni: $text\n")
        history.put(turn("user", text))
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", rules))))
            .put("contents", history)
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            .toString()
        thread {
            val reply = runCatching {
                val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    .openConnection() as HttpURLConnection
                c.connectTimeout = 20000
                c.readTimeout = 60000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", k)
                c.outputStream.use { it.write(body.toByteArray()) }
                if (c.responseCode != 200) error("Error ${c.responseCode}")
                JSONObject(c.inputStream.bufferedReader().readText())
                    .getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
            }
            runOnUiThread {
                busy = false
                reply.mapCatching { JSONObject(it) }.onSuccess {
                    history.put(turn("model", it.toString()))
                    say(it.optString("say"))
                    act(it.optString("action"), it.optString("arg"))
                }.onFailure {
                    history.remove(history.length() - 1)
                    say("Somossa: ${it.message}")
                }
            }
        }
    }

    private fun say(text: String) {
        log.append("Sathi: $text\n")
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "r")
    }

    private fun act(action: String, arg: String) {
        try {
            when (action) {
                "open" -> {
                    val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    val app = packageManager.queryIntentActivities(main, 0)
                        .firstOrNull { arg.isNotBlank() && it.loadLabel(packageManager).toString().contains(arg, true) }
                    if (app == null) say("$arg pelam na")
                    else startActivity(packageManager.getLaunchIntentForPackage(app.activityInfo.packageName))
                }
                "dial" -> startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(arg))))
                "alarm" -> {
                    val (h, m) = arg.split(":").map { it.toInt() }
                    startActivity(Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m))
                }
                "search" -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(arg))))
                "torch_on", "torch_off" -> {
                    val cm = getSystemService(CameraManager::class.java)
                    val id = cm.cameraIdList.first { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                    cm.setTorchMode(id, action == "torch_on")
                }
            }
        } catch (e: Exception) { say("Kajta korte parlam na") }
    }

    override fun onDestroy() { tts.shutdown(); super.onDestroy() }
}
