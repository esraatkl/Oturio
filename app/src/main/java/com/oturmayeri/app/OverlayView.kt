package com.oturmayeri.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** Colab draw_boxes() karşılığı: kişiler mavi, dolu yer kırmızı, boş yer yeşil. */
object BoxPainter {
    val PERSON = Color.rgb(0, 160, 255)
    val OCCUPIED = Color.rgb(255, 0, 0)
    val EMPTY = Color.rgb(0, 200, 0)

    fun label(s: Seat): String =
        "${s.name} ${if (s.occupied) "DOLU" else "BOŞ"} ${String.format(java.util.Locale.US, "%.1f", s.dist)}m"

    /** scale/dx/dy: görüntü koordinatından tuval koordinatına dönüşüm. */
    fun draw(
        canvas: Canvas, dets: List<Det>, seats: List<Seat>,
        scale: Float, dx: Float, dy: Float, density: Float
    ) {
        val stroke = Paint().apply { style = Paint.Style.STROKE; isAntiAlias = true }
        val text = Paint().apply {
            style = Paint.Style.FILL; isAntiAlias = true; textSize = 16f * density
            isFakeBoldText = true
        }
        val bg = Paint().apply { style = Paint.Style.FILL; color = Color.argb(150, 0, 0, 0) }
        fun x(v: Double) = (v * scale + dx).toFloat()
        fun y(v: Double) = (v * scale + dy).toFloat()

        stroke.strokeWidth = 2f * density
        stroke.color = PERSON
        for (d in dets) if (d.cls == 2) canvas.drawRect(x(d.box[0]), y(d.box[1]), x(d.box[2]), y(d.box[3]), stroke)

        stroke.strokeWidth = 3f * density
        for (s in seats) {
            val c = if (s.occupied) OCCUPIED else EMPTY
            stroke.color = c
            val l = x(s.box[0]); val t = y(s.box[1])
            canvas.drawRect(l, t, x(s.box[2]), y(s.box[3]), stroke)
            val txt = label(s)
            val ty = max(text.textSize + 2, t - 6)
            canvas.drawRect(l, ty - text.textSize, l + text.measureText(txt) + 6, ty + 4, bg)
            text.color = c
            canvas.drawText(txt, l + 3, ty, text)
        }
    }
}

/** Kamera önizlemesinin üstüne kutuları çizer (önizleme FIT_CENTER ölçeklenir). */
class OverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private var dets: List<Det> = emptyList()
    private var seats: List<Seat> = emptyList()
    private var imgW = 0
    private var imgH = 0

    fun update(dets: List<Det>, seats: List<Seat>, imgW: Int, imgH: Int) {
        this.dets = dets; this.seats = seats; this.imgW = imgW; this.imgH = imgH
        invalidate()
    }

    fun clear() = update(emptyList(), emptyList(), 0, 0)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (imgW == 0 || imgH == 0) return
        val scale = min(width.toFloat() / imgW, height.toFloat() / imgH)
        val dx = (width - imgW * scale) / 2f
        val dy = (height - imgH * scale) / 2f
        BoxPainter.draw(canvas, dets, seats, scale, dx, dy, resources.displayMetrics.density)
    }
}
