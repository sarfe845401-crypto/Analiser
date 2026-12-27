package com.sarfe.liveanalyser

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

class CaptureService : Service(), TextToSpeech.OnInitListener {
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var window: WindowManager? = null
    private var bubble: Button? = null
    private var tts: TextToSpeech? = null
    private var apiKey = ""
    private var busy = false
    private val worker = Executors.newSingleThreadExecutor()
    override fun onCreate() { super.onCreate(); tts = TextToSpeech(this, this); createChannel() }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(9, notification())
        apiKey = intent?.getStringExtra("apiKey") ?: ""
        val code = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION") val data = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra("projectionData", Intent::class.java) else intent?.getParcelableExtra("projectionData")
        if (code != Activity.RESULT_OK || data == null || apiKey.isBlank()) { stopSelf(); return START_NOT_STICKY }
        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = mgr.getMediaProjection(code, data)
            projection?.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, android.os.Handler(mainLooper))
            showBubble()
        } catch (e: Exception) { Toast.makeText(this, "Screen capture शुरू नहीं हुआ: ${e.message}", Toast.LENGTH_LONG).show(); stopSelf() }
        return START_NOT_STICKY
    }
    private fun showBubble() {
        window = getSystemService(WINDOW_SERVICE) as WindowManager
        bubble = Button(this).apply { text = "ANALYZE"; textSize = 12f; setTextColor(0xFFFFFFFF.toInt()); setBackgroundColor(0xFFE32643.toInt()); setOnClickListener { captureAndAnalyse() } }
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val p = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT)
        p.gravity = Gravity.TOP or Gravity.END; p.x = 18; p.y = 180
        window?.addView(bubble, p)
    }
    private fun captureAndAnalyse() {
        if (busy) return
        busy = true; bubble?.text = "WAIT..."
        try {
            val dm = resources.displayMetrics
            reader = ImageReader.newInstance(dm.widthPixels, dm.heightPixels, PixelFormat.RGBA_8888, 2)
            reader?.setOnImageAvailableListener({ r ->
                val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val plane = img.planes[0]; val buffer = plane.buffer; val pixelStride = plane.pixelStride; val rowStride = plane.rowStride
                    val padded = Bitmap.createBitmap(rowStride / pixelStride, dm.heightPixels, Bitmap.Config.ARGB_8888)
                    padded.copyPixelsFromBuffer(buffer)
                    val bmp = Bitmap.createBitmap(padded, 0, 0, dm.widthPixels, dm.heightPixels)
                    padded.recycle(); img.close(); reader?.setOnImageAvailableListener(null, null)
                    display?.release(); display = null; reader?.close(); reader = null
                    val out = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 72, out); bmp.recycle()
                    askGemini(out.toByteArray())
                } catch (e: Exception) { img.close(); finishBusy("स्क्रीन पढ़ने में समस्या") }
            }, android.os.Handler(mainLooper))
            display = projection?.createVirtualDisplay("SarfeCapture", dm.widthPixels, dm.heightPixels, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, null)
        } catch (e: Exception) { finishBusy("Capture error: ${e.message}") }
    }
    private fun askGemini(bytes: ByteArray) {
        worker.execute {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply { requestMethod = "POST"; connectTimeout = 20000; readTimeout = 30000; doOutput = true; setRequestProperty("Content-Type", "application/json") }
                val prompt = "तुम Game Changer 5 के लाइव क्रिकेट सलाहकार हो। स्क्रीन देखकर बताओ कि अभी बल्लेबाजी या गेंदबाजी में सबसे सही अगला कदम क्या है। केवल स्क्रीन से जो स्पष्ट हो उसी पर सलाह दो; अनुमान को अनुमान बताओ। जवाब सरल हिंदी में अधिकतम 2 छोटे वाक्य हों।"
                val part = JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)))
                val body = JSONObject().put("contents", org.json.JSONArray().put(JSONObject().put("parts", org.json.JSONArray().put(JSONObject().put("text", prompt)).put(part))))
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                val response = stream.bufferedReader().use { it.readText() }; conn.disconnect()
                val root = JSONObject(response)
                if (root.has("error")) throw Exception(root.getJSONObject("error").optString("message", "Gemini API error"))
                val answer = root.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0).optString("text", "सलाह उपलब्ध नहीं है")
                runOnMain { bubble?.text = "फिर ANALYZE"; tts?.speak(answer, TextToSpeech.QUEUE_FLUSH, null, "sarfe_advice"); Toast.makeText(this, answer, Toast.LENGTH_LONG).show(); busy = false }
            } catch (e: Exception) { finishBusy("AI error: ${e.message}") }
        }
    }
    private fun runOnMain(f: () -> Unit) { android.os.Handler(mainLooper).post(f) }
    private fun finishBusy(message: String) { runOnMain { bubble?.text = "ANALYZE"; busy = false; Toast.makeText(this, message, Toast.LENGTH_LONG).show() } }
    override fun onInit(status: Int) { if (status == TextToSpeech.SUCCESS) tts?.language = Locale("hi", "IN") }
    private fun createChannel() { if (Build.VERSION.SDK_INT >= 26) { val ch = NotificationChannel("sarfe_capture", "SARFE Live Analyser", NotificationManager.IMPORTANCE_LOW); getSystemService(NotificationManager::class.java).createNotificationChannel(ch) } }
    private fun notification(): Notification { val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "sarfe_capture") else Notification.Builder(this); return b.setContentTitle("SARFE LIVE ANALYSER चालू है").setContentText("गेम में ANALYZE बटन दबाकर सलाह लें").setSmallIcon(android.R.drawable.ic_menu_view).build() }
    override fun onDestroy() { try { bubble?.let { window?.removeView(it) } } catch (_: Exception) {}; display?.release(); reader?.close(); projection?.stop(); tts?.shutdown(); worker.shutdownNow(); super.onDestroy() }
}
