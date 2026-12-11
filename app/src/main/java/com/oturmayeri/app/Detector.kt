package com.oturmayeri.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel

/**
 * model.tflite'ı yükler ve Colab'daki detect() fonksiyonunun yaptığını yapar:
 * letterbox (gri 114 dolgu) -> RGB / 255 -> model -> güven filtresi + NMS -> orijinal koordinatlar.
 * Hem NCHW [1,3,640,640] hem NHWC [1,640,640,3] girişli modelleri destekler.
 */
class Detector(context: Context, assetName: String = "model.tflite") : AutoCloseable {

    private val interpreter: Interpreter
    private val size: Int
    private val nchw: Boolean
    private val channels: Int
    private val anchors: Int
    private val channelsFirstOut: Boolean
    private val input: ByteBuffer
    private val output: ByteBuffer
    private val pixels: IntArray
    private val outArr: FloatArray
    private val letterboxBmp: Bitmap
    private val lbCanvas: Canvas
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        val fd = context.assets.openFd(assetName)
        val model = FileInputStream(fd.fileDescriptor).channel
            .map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        val opts = Interpreter.Options().apply { setNumThreads(4) }
        interpreter = Interpreter(model, opts)

        val inT = interpreter.getInputTensor(0)
        val inShape = inT.shape()
        require(inT.dataType() == DataType.FLOAT32) { "Model girişi float32 olmalı (bulunan: ${inT.dataType()})" }
        require(inShape.size == 4) { "Beklenmeyen giriş şekli: ${inShape.contentToString()}" }
        nchw = inShape[1] == 3
        size = if (nchw) inShape[2] else inShape[1]

        val outT = interpreter.getOutputTensor(0)
        val os = outT.shape()   // [1, 7, 8400] veya [1, 8400, 7]
        require(os.size == 3) { "Beklenmeyen çıkış şekli: ${os.contentToString()}" }
        channelsFirstOut = os[1] < os[2]
        channels = if (channelsFirstOut) os[1] else os[2]
        anchors = if (channelsFirstOut) os[2] else os[1]

        input = ByteBuffer.allocateDirect(4 * 3 * size * size).order(ByteOrder.nativeOrder())
        output = ByteBuffer.allocateDirect(4 * channels * anchors).order(ByteOrder.nativeOrder())
        pixels = IntArray(size * size)
        outArr = FloatArray(channels * anchors)
        letterboxBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        lbCanvas = Canvas(letterboxBmp)
    }

    /** Görüntüdeki tespitleri döndürür (kutular görüntünün kendi piksel koordinatında). */
    @Synchronized
    fun detect(bmp: Bitmap, conf: Double = SeatConfig.CONF): List<Det> {
        val src = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
        val lb = Letterbox(src.width, src.height, size)

        // Letterbox: gri (114) zemin + ortalanmış, oranı korunmuş görüntü
        lbCanvas.drawColor(Color.rgb(114, 114, 114))
        lbCanvas.drawBitmap(
            src, null,
            Rect(lb.left, lb.top, lb.left + lb.newW, lb.top + lb.newH), paint
        )
        letterboxBmp.getPixels(pixels, 0, size, 0, 0, size, size)

        // RGB, 0-1 aralığı
        input.rewind()
        val fb: FloatBuffer = input.asFloatBuffer()
        val plane = size * size
        if (nchw) {
            for (i in 0 until plane) {
                val p = pixels[i]
                fb.put(i, ((p shr 16) and 0xFF) / 255f)
                fb.put(plane + i, ((p shr 8) and 0xFF) / 255f)
                fb.put(2 * plane + i, (p and 0xFF) / 255f)
            }
        } else {
            for (i in 0 until plane) {
                val p = pixels[i]
                fb.put(3 * i, ((p shr 16) and 0xFF) / 255f)
                fb.put(3 * i + 1, ((p shr 8) and 0xFF) / 255f)
                fb.put(3 * i + 2, (p and 0xFF) / 255f)
            }
        }

        input.rewind()
        output.rewind()
        interpreter.run(input, output)
        output.rewind()
        val ofb = output.asFloatBuffer()
        if (channelsFirstOut) {
            ofb.get(outArr)
        } else {
            // [anchors, channels] -> [channels, anchors]
            for (i in 0 until anchors) for (c in 0 until channels) {
                outArr[c * anchors + i] = ofb.get(i * channels + c)
            }
        }

        // Kutular normalize mi (0-1) yoksa piksel mi? Ultralytics TFLite çıktıları normalizedir.
        var maxCoord = 0f
        for (i in 0 until 4 * anchors) if (outArr[i] > maxCoord) maxCoord = outArr[i]
        val normalized = maxCoord <= 2f

        return SeatLogic.decode(outArr, channels, anchors, lb, normalized, conf)
    }

    override fun close() {
        interpreter.close()
    }
}
