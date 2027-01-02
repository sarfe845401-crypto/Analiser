package com.sarfe.liveanalyser

import android.Manifest
import androidx.activity.ComponentActivity
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class BallCameraActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var status: TextView
    private lateinit var fpsText: TextView
    private lateinit var recordButton: Button
    private lateinit var cameraExecutor: ExecutorService
    private val mainHandler = Handler(Looper.getMainLooper())
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var frameCount = 0
    private var lastFpsTime = 0L
    private val permissionRequest = 7301

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildUi()
        if (hasCameraPermission()) startCamera() else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), permissionRequest)
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 18, 16, 16)
            setBackgroundColor(0xFF09090D.toInt())
        }
        val heading = TextView(this).apply {
            text = "SARFE CRICKET AI  •  CAMERA"
            textSize = 20f
            setTextColor(0xFFFF4058.toInt())
            gravity = Gravity.CENTER
        }
        val sub = TextView(this).apply {
            text = "ग्राउंड कैमरा सेटअप  |  कैमरा पिच और बल्लेबाज की ओर स्थिर रखें"
            textSize = 13f
            setTextColor(0xFFE5E5E5.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 12)
        }
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        status = TextView(this).apply {
            text = "कैमरा शुरू हो रहा है…"
            textSize = 14f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(4, 12, 4, 4)
        }
        fpsText = TextView(this).apply {
            text = "Camera FPS: --"
            textSize = 13f
            setTextColor(0xFFFFB5BE.toInt())
            setPadding(4, 4, 4, 12)
        }
        recordButton = Button(this).apply {
            text = "●  गेंदों की रिकॉर्डिंग शुरू करें"
            setOnClickListener { if (activeRecording == null) startRecording() else stopRecording() }
        }
        val info = TextView(this).apply {
            text = "पहला चरण: कैमरा प्रीव्यू और डिलीवरी वीडियो रिकॉर्डिंग। इस बिल्ड में बॉल की स्पीड/स्विंग अभी मापी नहीं जाती; उसके लिए अगला CV ट्रैकिंग चरण और ग्राउंड कैलिब्रेशन जोड़ा जाएगा।"
            textSize = 12f
            setTextColor(0xFFB8B8C2.toInt())
            setPadding(4, 10, 4, 0)
        }
        root.addView(heading)
        root.addView(sub)
        root.addView(previewView, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(status)
        root.addView(fpsText)
        root.addView(recordButton)
        root.addView(info)
        setContentView(root)
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.higherQualityOrLowerThan(Quality.HD)))
                    .build()
                val captureUseCase = VideoCapture.withOutput(recorder)
                videoCapture = captureUseCase
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { image ->
                    frameCount++
                    val now = System.currentTimeMillis()
                    if (lastFpsTime == 0L) lastFpsTime = now
                    if (now - lastFpsTime >= 1000L) {
                        val measured = frameCount * 1000f / (now - lastFpsTime)
                        frameCount = 0
                        lastFpsTime = now
                        runOnUiThread { fpsText.text = "Camera FPS: %.1f".format(measured) }
                    }
                    image.close()
                }
                provider.unbindAll()
                val useCaseGroup = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(captureUseCase)
                    .addUseCase(analysis)
                    .build()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, useCaseGroup)
                status.text = "कैमरा तैयार • पिच को पूरे फ्रेम में रखें"
            } catch (e: Exception) {
                status.text = "कैमरा शुरू नहीं हुआ: ${e.localizedMessage ?: "unknown error"}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startRecording() {
        val capture = videoCapture ?: run {
            Toast.makeText(this, "कैमरा अभी तैयार नहीं है", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val folder = File(getExternalFilesDir(null), "deliveries").apply { mkdirs() }
            val file = File(folder, "delivery_${System.currentTimeMillis()}.mp4")
            val options = FileOutputOptions.Builder(file).build()
            activeRecording = capture.output.prepareRecording(this, options)
                .start(ContextCompat.getMainExecutor(this)) { event ->
                    when (event) {
                        is androidx.camera.video.VideoRecordEvent.Start -> {
                            recordButton.text = "■  रिकॉर्डिंग रोकें"
                            status.text = "REC • डिलीवरी रिकॉर्ड हो रही है"
                        }
                        is androidx.camera.video.VideoRecordEvent.Finalize -> {
                            activeRecording = null
                            recordButton.text = "●  गेंदों की रिकॉर्डिंग शुरू करें"
                            if (event.hasError()) {
                                status.text = "रिकॉर्डिंग में समस्या: ${event.error}"
                            } else {
                                status.text = "वीडियो सेव हुआ: ${file.name}"
                                Toast.makeText(this, "डिलीवरी वीडियो सेव हो गया", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
        } catch (e: Exception) {
            activeRecording = null
            status.text = "रिकॉर्डिंग शुरू नहीं हुई: ${e.localizedMessage}"
        }
    }

    private fun stopRecording() {
        activeRecording?.stop()
        recordButton.isEnabled = false
        mainHandler.postDelayed({ recordButton.isEnabled = true }, 700)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequest && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else if (requestCode == permissionRequest) {
            status.text = "कैमरा अनुमति जरूरी है। Android Settings में अनुमति दें।"
        }
    }

    override fun onDestroy() {
        activeRecording?.stop()
        cameraExecutor.shutdown()
        super.onDestroy()
    }
}
