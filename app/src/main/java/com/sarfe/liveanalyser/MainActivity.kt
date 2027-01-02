package com.sarfe.liveanalyser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var keyInput: EditText
    private val projectionRequest = 4102

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 28, 24, 28)
            setBackgroundColor(0xFF101014.toInt())
        }
        val title = TextView(this).apply {
            text = "SARFE CRICKET AI"
            textSize = 27f
            setTextColor(0xFFFF3B50.toInt())
            gravity = Gravity.CENTER
        }
        val desc = TextView(this).apply {
            text = "GROUND CAMERA + GAME ANALYSER\nएक मोबाइल कैमरे से ग्राउंड की डिलीवरी रिकॉर्ड करें या Game Changer 5 की स्क्रीन का AI विश्लेषण करें।"
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 18, 0, 18)
        }
        val cameraButton = Button(this).apply {
            text = "🏏  ग्राउंड कैमरा खोलें"
            setOnClickListener { startActivity(Intent(this@MainActivity, BallCameraActivity::class.java)) }
        }
        val divider = TextView(this).apply {
            text = "GAME CHANGER 5 SCREEN ANALYSER"
            textSize = 12f
            setTextColor(0xFFFF9AA8.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 8)
        }
        keyInput = EditText(this).apply {
            hint = "Gemini API Key (फोन में ही सेव होगी)"
            setSingleLine(true)
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())
        }
        val start = Button(this).apply {
            text = "गेम स्क्रीन एनालाइज़र चालू करें"
            setOnClickListener { beginCapture() }
        }
        val note = TextView(this).apply {
            text = "ग्राउंड कैमरा मोड में अभी वीडियो रिकॉर्डिंग और कैमरा FPS उपलब्ध हैं। गेंद की स्पीड/स्विंग और बैटिंग ट्रैकिंग अगला विकास चरण है।"
            textSize = 12f
            setTextColor(0xFFCCCCCC.toInt())
            setPadding(0, 18, 0, 0)
        }
        root.addView(title)
        root.addView(desc)
        root.addView(cameraButton)
        root.addView(divider)
        root.addView(keyInput)
        root.addView(start)
        root.addView(note)
        setContentView(root)
        keyInput.setText(getPreferences(Context.MODE_PRIVATE).getString("gemini_key", ""))
    }

    private fun beginCapture() {
        val key = keyInput.text.toString().trim()
        if (key.isEmpty()) { keyInput.error = "Gemini API Key जरूरी है"; return }
        getPreferences(Context.MODE_PRIVATE).edit().putString("gemini_key", key).apply()
        if (!Settings.canDrawOverlays(this)) {
            startActivityForResult(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")), 4101)
            return
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), projectionRequest)
    }

    @Deprecated("Android activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 4101) {
            if (Settings.canDrawOverlays(this)) beginCapture()
            return
        }
        if (requestCode == projectionRequest) {
            if (resultCode != RESULT_OK || data == null) {
                android.widget.Toast.makeText(this, "स्क्रीन शेयर अनुमति नहीं मिली", android.widget.Toast.LENGTH_LONG).show()
                return
            }
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra("resultCode", resultCode)
                putExtra("projectionData", data)
                putExtra("apiKey", keyInput.text.toString().trim())
            }
            try {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
                android.widget.Toast.makeText(this, "एनालाइज़र चालू हो रहा है। अब Game Changer 5 खोलें।", android.widget.Toast.LENGTH_LONG).show()
                finish()
            } catch (e: Exception) {
                android.widget.Toast.makeText(this, "Service शुरू नहीं हुई: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
}
