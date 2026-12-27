package com.sarfe.liveanalyser

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class CaptureService : Service(), TextToSpeech.OnInitListener {
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var window: WindowManager? = null
    private var bubble: Button? = null
    private var resultView: TextView? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: String? = null
    private var apiKey = ""
    private val busy = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var captureRequested = false
    private var lastCaptureAt = 0L
    private var screenWidth = 0
    private var screenHeight = 0
    private var density = 0

    override fun onCreate() {
        super.onCreate()
        tts = TextToSpeech(this, this)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(9, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(9, notification)
        }
        apiKey = intent?.getStringExtra("apiKey") ?: ""
        val code = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data = if (Build.VERSION.SDK_INT >= 33)
            intent?.getParcelableExtra("projectionData", Intent::class.java)
        else intent?.getParcelableExtra("projectionData")

        if (projection == null) {
            if (code != Activity.RESULT_OK || data == null || apiKey.isBlank()) {
                showToast("Screen permission या Gemini API key नहीं मिली")
                stopSelf()
                return START_NOT_STICKY
            }
            try {
                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                projection = mgr.getMediaProjection(code, data)
                projection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        showToast("Screen sharing बंद हो गई। ऐप दोबारा खोलकर Start करें।")
                        stopSelf()
                    }
                }, main)
                setupCapture()
                showBubble()
            } catch (e: Exception) {
                showToast("शुरू नहीं हुआ: ${e.message}")
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun setupCapture() {
        val dm = resources.displayMetrics
        screenWidth = dm.widthPixels
        screenHeight = dm.heightPixels
        density = dm.densityDpi
        reader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 3)
        reader?.setOnImageAvailableListener({ r ->
            val image = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            try {
                if (!captureRequested || busy.get().not()) return@setOnImageAvailableListener
                val now = System.currentTimeMillis()
                if (now - lastCaptureAt < 500) return@setOnImageAvailableListener
                lastCaptureAt = now
                val plane = image.planes[0]
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val paddedWidth = rowStride / pixelStride
                val padded = Bitmap.createBitmap(paddedWidth, screenHeight, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                val bitmap = Bitmap.createBitmap(padded, 0, 0, screenWidth, screenHeight)
                padded.recycle()
                captureRequested = false
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)
                bitmap.recycle()
                askGemini(out.toByteArray())
            } catch (e: Exception) {
                captureRequested = false
                finishBusy("स्क्रीन पढ़ने में समस्या: ${e.message}")
            } finally {
                image.close()
            }
        }, main)
        display = projection?.createVirtualDisplay(
            "SarfeGameChanger5", screenWidth, screenHeight, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader?.surface, null, main
        )
        if (display == null) throw IllegalStateException("Virtual display नहीं बना")
    }

    private fun showBubble() {
        window = getSystemService(WINDOW_SERVICE) as WindowManager
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 8, 12, 8)
            setBackgroundColor(0xEE17171D.toInt())
        }
        bubble = Button(this).apply {
            text = "🏏 ANALYZE"
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xFFE32643.toInt())
            setOnClickListener { captureAndAnalyse() }
        }
        resultView = TextView(this).apply {
            text = "Game Changer 5 के लिए तैयार"
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt()
            setPadding(8, 8, 8, 8)
        }
        panel.addView(bubble)
        panel.addView(resultView)
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.END
        p.x = 12; p.y = 150
        panel.setOnTouchListener(object : android.view.View.OnTouchListener {
            private var sx = 0f; private var sy = 0f; private var ox = 0; private var oy = 0
            override fun onTouch(v: android.view.View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> { sx=event.rawX; sy=event.rawY; ox=p.x; oy=p.y; return false }
                    MotionEvent.ACTION_MOVE -> { p.x=(ox-(event.rawX-sx)).toInt().coerceAtLeast(0); p.y=(oy+(event.rawY-sy)).toInt().coerceAtLeast(0); try { window?.updateViewLayout(panel,p) } catch (_: Exception) {}; return true }
                }
                return false
            }
        })
        try { window?.addView(panel, p) } catch (e: Exception) {
            showToast("Overlay नहीं दिखा: ${e.message}")
            stopSelf()
        }
    }

    private fun captureAndAnalyse() {
        if (!busy.compareAndSet(false, true)) return
        if (projection == null || display == null || reader == null) {
            finishBusy("Screen capture बंद है। ऐप दोबारा खोलकर Start करें।")
            return
        }
        main.post {
            bubble?.text = "स्क्रीन पढ़ रहा..."
            resultView?.text = "Game Changer 5 की स्क्रीन पढ़ी जा रही है…"
            captureRequested = true
        }
        main.postDelayed({
            if (busy.get() && captureRequested) {
                captureRequested = false
                finishBusy("स्क्रीन फ्रेम नहीं मिला। गेम को सामने रखकर फिर दबाएँ।")
            }
        }, 5000)
    }

    private fun askGemini(bytes: ByteArray) {
        worker.execute {
            var conn: HttpURLConnection? = null
            try {
                val endpoint = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent")
                conn = (endpoint.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 20000
                    readTimeout = 35000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("x-goog-api-key", apiKey)
                }
                val prompt = """तुम SARFE LIVE ANALYSER हो और Game Changer 5 मोबाइल क्रिकेट गेम के सटीक स्क्रीन-आधारित batting coach हो।
सबसे पहले स्क्रीन की स्थिति पहचानो: batting, bowling, field setting, या main menu। केवल स्क्रीन पर दिख रहे संकेतों के आधार पर पहचानो।
मेन्यू में Play Match, Game Changer, Squad, Modes या Door दिखें तो केवल मेन्यू बताओ और Play Match चुनने को कहो; क्रिकेट शॉट की सलाह मत दो।
बैटिंग के लिए ज्ञात कंट्रोल हैं: Advance, Front Foot, Back Foot, Good Length, Loft, Stroke, Push और direction चुनने वाला circle। इनमें से किसी कंट्रोल का नाम तभी लो जब वह स्क्रीन पर स्पष्ट दिखता हो या गेम की इस batting interface में साफ तौर पर उपलब्ध हो। छिपे/न दिख रहे बटन की कल्पना मत करो।
महत्वपूर्ण: स्थिर स्क्रीनशॉट से गेंद की वास्तविक गति, bounce, exact line या timing हमेशा पता नहीं चलती। अगर गेंद/पिच/लाइन साफ दिखाई नहीं देती तो उसे तथ्य की तरह मत बताओ; साफ कहो कि गेंद की लेंथ स्पष्ट नहीं है और अगली स्पष्ट स्क्रीन पर फिर Analyze दबाएँ।
शॉट चुनने के नियम:
- गेंद छोटी/पीछे उठती दिखे और यह संकेत साफ हो: Back Foot को प्राथमिकता दो; उपलब्ध सुरक्षित विकल्प में Push या Stroke चुनो। Loft केवल स्पष्ट आसान scoring ball और पर्याप्त जगह दिखने पर।
- गेंद फुल/आगे पिच होती दिखे और यह संकेत साफ हो: Front Foot को प्राथमिकता दो; सुरक्षित रन के लिए Push या नियंत्रित Stroke चुनो।
- गेंद reach से बाहर या आगे खेलने योग्य दिखे और Advance कंट्रोल स्पष्ट उपलब्ध हो: तभी Advance सुझाओ; केवल अनुमान से नहीं।
- Good Length को गेंद की वास्तविक लेंथ का प्रमाण मत मानो; इसे तभी चुनो जब यह स्क्रीन पर एक selectable control हो और गेम की स्थिति में उसका अर्थ स्पष्ट हो।
- जोखिम कम रखने के लिए अनिश्चित स्थिति में Loft मत सुझाओ। दिशा circle में दिशा/लेबल साफ पढ़े बिना कोई direction मत बताओ।
हर बैटिंग सलाह में एक प्राथमिक action दो: footwork/control + shot; direction केवल स्पष्ट होने पर। जोखिम कम/मध्यम/ज्यादा बताओ, लेकिन कारण स्क्रीन पर दिखे तथ्यों से ही दो।
गेंदबाजी स्क्रीन पर केवल दिख रहे bowling controls में से सलाह दो। Field placement तभी सुझाओ जब field setting और खिलाड़ी की जगहें साफ दिखें।
स्कोर, ओवर, विकेट, खिलाड़ी, गेंदबाज, फील्डर, बटन या दिशा कभी मत गढ़ो। यदि स्क्रीन धुंधली, बीच के animation में, या batting/bowling पहचानने योग्य नहीं है, तो सलाह रोककर उपयोगकर्ता से सही gameplay screen पर Analyze दबाने को कहो।
जवाब सरल बोलचाल की हिंदी में दो: पहले एक छोटा action, फिर एक छोटा कारण; अधिकतम 2 वाक्य। कोई auto-click या game control करने का दावा मत करो। AI केवल सलाह देता है।"""
                val imagePart = JSONObject().put("inline_data",
                    JSONObject().put("mime_type", "image/jpeg")
                        .put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)))
                val body = JSONObject().put("contents", org.json.JSONArray().put(
                    JSONObject().put("parts", org.json.JSONArray()
                        .put(JSONObject().put("text", prompt)).put(imagePart))))
                    .put("generationConfig", JSONObject().put("temperature", 0.3).put("maxOutputTokens", 180))
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val status = conn.responseCode
                val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                val response = stream?.bufferedReader()?.use { it.readText() } ?: ""
                if (status !in 200..299) {
                    val msg = try { JSONObject(response).getJSONObject("error").optString("message", "HTTP $status") } catch (_: Exception) { "HTTP $status" }
                    throw Exception(msg)
                }
                val root = JSONObject(response)
                val parts = root.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                val answer = (0 until parts.length()).map { parts.getJSONObject(it).optString("text", "") }.joinToString(" ").trim()
                if (answer.isBlank()) throw Exception("Gemini ने खाली जवाब दिया")
                runOnMain {
                    bubble?.text = "🏏 फिर ANALYZE"
                    resultView?.text = answer
                    speakAdvice(answer)
                    busy.set(false)
                }
            } catch (e: Exception) {
                finishBusy("AI समस्या: ${e.message ?: "जवाब नहीं मिला"}")
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun speakAdvice(message: String) {
        if (!ttsReady || tts == null) {
            pendingSpeech = message
            return
        }
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "sarfe_advice_${System.currentTimeMillis()}")
    }

    private fun runOnMain(action: () -> Unit) = main.post(action)
    private fun showToast(message: String) = runOnMain { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    private fun finishBusy(message: String) = runOnMain {
        bubble?.text = "🏏 ANALYZE"
        resultView?.text = message
        speakAdvice(message)
        busy.set(false)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("hi", "IN"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.language = Locale.getDefault()
            }
            ttsReady = true
            pendingSpeech?.let { speakAdvice(it); pendingSpeech = null }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel("sarfe_capture", "SARFE Live Analyser", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(): Notification {
        val launch = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "sarfe_capture") else Notification.Builder(this)
        return builder.setContentTitle("SARFE LIVE ANALYSER चालू है")
            .setContentText("Game Changer 5 में लाल ANALYZE बटन दबाकर सलाह लें")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(launch).setOngoing(true).build()
    }

    override fun onDestroy() {
        try { bubble?.parent?.let { window?.removeView(it as android.view.View) } } catch (_: Exception) {}
        display?.release()
        reader?.close()
        projection?.stop()
        tts?.shutdown()
        worker.shutdownNow()
        super.onDestroy()
    }
}
