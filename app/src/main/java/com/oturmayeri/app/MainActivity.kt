package com.oturmayeri.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.Log
import android.util.Size
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max

class MainActivity : ComponentActivity() {

    private enum class Mode { LIVE, PAUSED, PHOTO }

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var photoView: ImageView
    private lateinit var msgText: TextView
    private lateinit var infoText: TextView
    private lateinit var btnToggle: Button
    private lateinit var btnPhoto: Button

    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile private var detector: Detector? = null
    private var cameraProvider: ProcessCameraProvider? = null
    @Volatile private var cameraFocalPx: Double? = null   // kameranın gerçek odak uzaklığı (piksel / uzun kenar başına)

    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    @Volatile private var mode = Mode.LIVE
    private val gate = SpeechGate(speakGap = 3.0, repeatGap = 15.0, stableN = 3)
    private var fps = 0.0
    private var tPrev = 0L

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else {
            msgText.text = getString(R.string.no_camera_permission)
            speak(getString(R.string.no_camera_permission))
        }
    }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) analyzePhoto(uri) else if (mode == Mode.PHOTO) backToCamera()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        previewView = findViewById(R.id.preview)
        overlay = findViewById(R.id.overlay)
        photoView = findViewById(R.id.photo)
        msgText = findViewById(R.id.msg)
        infoText = findViewById(R.id.info)
        btnToggle = findViewById(R.id.btnToggle)
        btnPhoto = findViewById(R.id.btnPhoto)
        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER

        btnToggle.setOnClickListener {
            when (mode) {
                Mode.LIVE -> pauseCamera()
                Mode.PAUSED -> resumeCamera()
                Mode.PHOTO -> backToCamera()
            }
        }
        btnPhoto.setOnClickListener {
            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }

        msgText.text = getString(R.string.loading)
        initTts()
        worker.execute {
            try {
                detector = Detector(this)
            } catch (e: Throwable) {
                Log.e(TAG, "Model yüklenemedi", e)
                runOnUiThread { msgText.text = getString(R.string.model_error, e.message ?: e.toString()) }
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }

    // ---------------- Ses (Colab'daki speechSynthesis, tr-TR, hız 0.95) ----------------
    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(Locale.forLanguageTag("tr-TR")) ?: TextToSpeech.LANG_NOT_SUPPORTED
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    ttsReady = false
                    infoText.text = getString(R.string.tts_missing)
                } else {
                    tts?.setSpeechRate(0.95f)
                    ttsReady = true
                    speak(getString(R.string.voice_on))
                }
            } else {
                infoText.text = getString(R.string.tts_missing)
            }
        }
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "msg")   // öncekini keser (speechSynthesis.cancel gibi)
    }

    // ---------------- Kamera ----------------
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraProvider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        val aspect = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
            .build()
        preview.setSurfaceProvider(previewView.surfaceProvider)

        // Colab'daki gibi 640x480 kareler
        val analysisSel = ResolutionSelector.Builder()
            .setAspectRatioStrategy(aspect)
            .setResolutionStrategy(
                ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
            )
            .build()
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(analysisSel)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        analysis.setAnalyzer(worker) { proxy -> analyzeFrame(proxy) }

        try {
            provider.unbindAll()
            val camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            readFocal(camera.cameraInfo)
            mode = Mode.LIVE
            gate.reset()
            btnToggle.text = getString(R.string.stop)
            previewView.visibility = View.VISIBLE
            overlay.visibility = View.VISIBLE
            photoView.visibility = View.GONE
        } catch (e: Exception) {
            Log.e(TAG, "Kamera açılamadı", e)
            msgText.text = getString(R.string.camera_error)
        }
    }

    /** Telefon kamerasının gerçek odak uzaklığını okur (Colab'daki sabit 65° yerine daha doğru mesafe). */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun readFocal(info: CameraInfo) {
        cameraFocalPx = try {
            val c = Camera2CameraInfo.from(info)
            val fl = c.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            val ss = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            if (fl != null && ss != null && fl > 0f && ss.width > 0f) {
                // mm cinsinden odak / sensörün uzun kenarı (mm) -> görüntünün uzun kenarı başına piksel
                fl.toDouble() / max(ss.width, ss.height).toDouble()
            } else null
        } catch (e: Exception) {
            null
        }
    }

    private fun focalPx(w: Int, h: Int, useCamera: Boolean): Double {
        val k = cameraFocalPx
        return if (useCamera && k != null) k * max(w, h) else SeatLogic.focalFromFov(w)
    }

    private fun pauseCamera() {
        cameraProvider?.unbindAll()
        tts?.stop()
        mode = Mode.PAUSED
        overlay.clear()
        btnToggle.text = getString(R.string.start)
        msgText.text = getString(R.string.paused)
    }

    private fun resumeCamera() {
        msgText.text = getString(R.string.loading)
        bindCamera()
    }

    private fun backToCamera() {
        photoView.setImageDrawable(null)
        resumeCamera()
    }

    private fun analyzeFrame(proxy: ImageProxy) {
        try {
            val det = detector ?: return
            if (mode != Mode.LIVE) return
            var bmp = proxy.toBitmap()
            val rot = proxy.imageInfo.rotationDegrees
            if (rot != 0) {
                val m = Matrix().apply { postRotate(rot.toFloat()) }
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }
            // Not: Colab'da dizüstü ön kamerası olduğu için görüntü aynalanıyordu.
            // Telefonun arka kamerası aynalı değildir; sol/sağ doğrudan doğrudur.
            val w = bmp.width
            val h = bmp.height
            val dets = det.detect(bmp)
            val seats = SeatLogic.analyze(dets, w, h, focalPx(w, h, useCamera = true))
            val msg = SeatLogic.buildMessage(seats)
            val now = SystemClock.elapsedRealtime()
            val say = gate.offer(msg, now / 1000.0)
            if (tPrev != 0L) fps = 0.9 * fps + 0.1 * (1000.0 / max(now - tPrev, 1L))
            tPrev = now
            val fpsNow = fps
            runOnUiThread {
                if (mode != Mode.LIVE) return@runOnUiThread
                overlay.update(dets, seats, w, h)
                msgText.text = msg
                infoText.text = String.format(Locale.US, "%.1f FPS", fpsNow)
                if (say != null) speak(say)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Kare işlenemedi", e)
        } finally {
            proxy.close()
        }
    }

    // ---------------- Fotoğrafla test (Colab Hücre 6) ----------------
    private fun analyzePhoto(uri: Uri) {
        cameraProvider?.unbindAll()
        mode = Mode.PHOTO
        tts?.stop()
        overlay.clear()
        previewView.visibility = View.GONE
        overlay.visibility = View.GONE
        photoView.visibility = View.VISIBLE
        btnToggle.text = getString(R.string.back_to_camera)
        msgText.text = getString(R.string.analyzing)
        worker.execute {
            try {
                val det = detector ?: throw IllegalStateException(getString(R.string.loading))
                val bmp = loadBitmap(uri)
                val dets = det.detect(bmp)
                val seats = SeatLogic.analyze(dets, bmp.width, bmp.height, focalPx(bmp.width, bmp.height, useCamera = false))
                val msg = SeatLogic.buildMessage(seats)
                val out = bmp.copy(Bitmap.Config.ARGB_8888, true)
                BoxPainter.draw(Canvas(out), dets, seats, 1f, 0f, 0f, max(out.width, out.height) / 640f)
                runOnUiThread {
                    if (mode != Mode.PHOTO) return@runOnUiThread
                    photoView.setImageBitmap(out)
                    msgText.text = msg
                    infoText.text = ""
                    speak(msg)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Fotoğraf işlenemedi", e)
                runOnUiThread { msgText.text = getString(R.string.photo_error) }
            }
        }
    }

    /** Fotoğrafı EXIF yönüne göre döndürerek ve aşırı büyükse küçülterek yükler. */
    private fun loadBitmap(uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw IllegalArgumentException("Görüntü okunamadı")
        val orientation = try {
            contentResolver.openInputStream(uri)!!.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    override fun onPause() {
        super.onPause()
        tts?.stop()
    }

    override fun onResume() {
        super.onResume()
        gate.reset()   // geri dönünce mevcut durum yeniden söylensin
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraProvider?.unbindAll()
        tts?.shutdown()
        worker.execute { detector?.close(); detector = null }
        worker.shutdown()
    }

    companion object {
        private const val TAG = "OturmaYeri"
    }
}
