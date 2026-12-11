package com.oturmayeri.app

import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Colab not defterindeki (Hücre 5 ve Hücre 7) mantığın birebir Kotlin karşılığı.
 * Bu dosya Android'e bağımlı değildir.
 */

/** Tek tespit: cls 0 sandalye, 1 bank, 2 kişi. Kutu orijinal görüntü pikselinde [x1, y1, x2, y2]. */
data class Det(val cls: Int, val box: DoubleArray, val conf: Double)

data class Seat(
    val cls: Int,
    val name: String,
    val box: DoubleArray,
    val occupied: Boolean,
    val direction: String,
    val dist: Double,
    val conf: Double
)

object SeatConfig {
    const val IMGSZ = 640
    const val CONF = 0.35        // tespit güven eşiği
    const val IOU = 0.7          // NMS eşiği (Ultralytics varsayılanı)
    const val MAX_DET = 300
    const val OCC_T = 0.30       // kişi-oturma alanı örtüşme eşiği (T)
    const val FOV_DEG = 65.0     // kamera yatay görüş açısı (kamera bilgisi okunamazsa kullanılır)
    val SEAT_NAME = mapOf(0 to "sandalye", 1 to "bank")
    val SEAT_H = mapOf(0 to 0.90, 1 to 0.85)   // varsayılan gerçek yükseklikler (m)
}

/** Ultralytics LetterBox (auto=False, center=True) ile aynı ölçek/dolgu hesabı. */
class Letterbox(val srcW: Int, val srcH: Int, val size: Int = SeatConfig.IMGSZ) {
    val gain: Double = min(size.toDouble() / srcH, size.toDouble() / srcW)
    val newW: Int = max(Math.rint(srcW * gain).toInt(), 1)
    val newH: Int = max(Math.rint(srcH * gain).toInt(), 1)
    val gainX: Double = newW.toDouble() / srcW
    val gainY: Double = newH.toDouble() / srcH
    val left: Int = Math.rint((size - newW) / 2.0 - 0.1).toInt()
    val top: Int = Math.rint((size - newH) / 2.0 - 0.1).toInt()
}

object SeatLogic {

    /**
     * Model çıktısını (4+nc) x N, kanal-önce düzende çözer; güven filtresi + sınıf bazlı NMS uygular,
     * kutuları orijinal görüntü koordinatına çevirir. Sonuç güvene göre azalan sıradadır (Ultralytics gibi).
     * @param out düz dizi, out[c * n + i]
     * @param normalized kutular 0-1 aralığında mı (true ise IMGSZ ile çarpılır)
     */
    fun decode(
        out: FloatArray, channels: Int, n: Int, lb: Letterbox,
        normalized: Boolean, conf: Double = SeatConfig.CONF
    ): List<Det> {
        val nc = channels - 4
        val cand = ArrayList<Det>()
        for (i in 0 until n) {
            var best = -1.0
            var bc = 0
            for (c in 0 until nc) {
                val s = out[(4 + c) * n + i].toDouble()
                if (s > best) { best = s; bc = c }
            }
            if (best <= conf) continue
            val k = if (normalized) lb.size.toDouble() else 1.0
            val cx = out[i] * k
            val cy = out[n + i] * k
            val w = out[2 * n + i] * k
            val h = out[3 * n + i] * k
            cand.add(Det(bc, doubleArrayOf(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), best))
        }
        cand.sortByDescending { it.conf }
        val keep = ArrayList<Det>()
        val removed = BooleanArray(cand.size)
        for (a in cand.indices) {
            if (removed[a]) continue
            keep.add(cand[a])
            if (keep.size >= SeatConfig.MAX_DET) break
            for (b in a + 1 until cand.size) {
                if (!removed[b] && cand[b].cls == cand[a].cls &&
                    iou(cand[a].box, cand[b].box) > SeatConfig.IOU
                ) removed[b] = true
            }
        }
        // 640x640 girişten orijinal görüntüye (Ultralytics scale_boxes)
        return keep.map { d ->
            val b = d.box
            val x1 = ((b[0] - lb.left) / lb.gainX).coerceIn(0.0, lb.srcW.toDouble())
            val y1 = ((b[1] - lb.top) / lb.gainY).coerceIn(0.0, lb.srcH.toDouble())
            val x2 = ((b[2] - lb.left) / lb.gainX).coerceIn(0.0, lb.srcW.toDouble())
            val y2 = ((b[3] - lb.top) / lb.gainY).coerceIn(0.0, lb.srcH.toDouble())
            Det(d.cls, doubleArrayOf(x1, y1, x2, y2), d.conf)
        }
    }

    private fun iou(a: DoubleArray, b: DoubleArray): Double {
        val inter = interArea(a, b)
        val ua = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
        return if (ua <= 0) 0.0 else inter / ua
    }

    fun interArea(a: DoubleArray, b: DoubleArray): Double {
        val x1 = max(a[0], b[0]); val y1 = max(a[1], b[1])
        val x2 = min(a[2], b[2]); val y2 = min(a[3], b[3])
        return max(0.0, x2 - x1) * max(0.0, y2 - y1)
    }

    /** Yatay görüş açısından odak uzaklığı (piksel) — Colab'daki f_px. */
    fun focalFromFov(width: Int, fovDeg: Double = SeatConfig.FOV_DEG): Double =
        (width / 2.0) / tan(Math.toRadians(fovDeg / 2))

    /** Colab analyze(): boş/dolu + yön + mesafe. */
    fun analyze(dets: List<Det>, W: Int, @Suppress("UNUSED_PARAMETER") H: Int, fPx: Double): List<Seat> {
        val persons = dets.filter { it.cls == 2 }
        val seats = ArrayList<Seat>()
        for (d in dets) {
            if (d.cls != 0 && d.cls != 1) continue
            val (x1, y1, x2, y2) = d.box.toList()
            val area = max((x2 - x1) * (y2 - y1), 1.0)
            var occupied = false
            for (p in persons) {
                val o = interArea(d.box, p.box) / area
                val pcx = (p.box[0] + p.box[2]) / 2
                if (o >= SeatConfig.OCC_T && x1 <= pcx && pcx <= x2) {
                    occupied = true
                    break
                }
            }
            val r = ((x1 + x2) / 2) / W
            val direction = if (r < 1.0 / 3) "solunuzda" else if (r < 2.0 / 3) "önünüzde" else "sağınızda"
            val dist = fPx * SeatConfig.SEAT_H.getValue(d.cls) / max(y2 - y1, 1.0)
            seats.add(Seat(d.cls, SeatConfig.SEAT_NAME.getValue(d.cls), d.box, occupied, direction, dist, d.conf))
        }
        return seats
    }

    private val NUM_TR = mapOf(
        2 to "bir", 3 to "bir buçuk", 4 to "iki", 5 to "iki buçuk", 6 to "üç",
        7 to "üç buçuk", 8 to "dört", 9 to "dört buçuk", 10 to "beş"
    )

    /** Python str.capitalize() karşılığı. */
    private fun cap(s: String): String =
        if (s.isEmpty()) s else s.substring(0, 1).uppercase() + s.substring(1)

    fun whereText(direction: String, d: Double): String {
        if (d < 0.75) return "$direction çok yakında"
        if (d > 5.25) return "$direction uzakta"
        // Python round() = yarımı çifte yuvarlama = Math.rint
        val half = min(5.0, max(1.0, Math.rint(d * 2) / 2))
        return "$direction yaklaşık ${NUM_TR.getValue(Math.rint(half * 2).toInt())} metre uzaklıkta"
    }

    fun buildMessage(seats: List<Seat>): String {
        if (seats.isEmpty()) return "Oturma yeri görünmüyor. Kamerayı yavaşça çevirin."
        val nearest = seats.minByOrNull { it.dist }!!
        val empties = seats.filter { !it.occupied }
        var msg = ""
        if (nearest.occupied) msg += "${cap(nearest.direction)} bir ${nearest.name} dolu. "
        if (empties.isNotEmpty()) {
            val e = empties.minByOrNull { it.dist }!!
            msg += "${cap(whereText(e.direction, e.dist))} boş ${e.name} var."
        } else {
            msg += "Görünen oturma yerlerinin hepsi dolu."
        }
        return msg.trim()
    }
}

/**
 * Colab run_live() içindeki konuşma kararı: mesaj art arda stableN karede aynıysa ve
 * (yeni mesaj + speakGap geçti) ya da (repeatGap geçti) ise seslendirilir.
 */
class SpeechGate(
    private val speakGap: Double = 3.0,
    private val repeatGap: Double = 15.0,
    private val stableN: Int = 3
) {
    private val hist = ArrayDeque<String>()
    private var lastMsg = ""
    private var lastT = 0.0

    /** @param now saniye cinsinden zaman. Seslendirilecekse mesajı, değilse null döndürür. */
    @Synchronized
    fun offer(msg: String, now: Double): String? {
        hist.addLast(msg)
        while (hist.size > stableN) hist.removeFirst()
        if (hist.size == stableN && hist.toSet().size == 1) {
            if ((msg != lastMsg && now - lastT >= speakGap) || (now - lastT >= repeatGap)) {
                lastMsg = msg
                lastT = now
                return msg
            }
        }
        return null
    }

    @Synchronized
    fun reset() {
        hist.clear(); lastMsg = ""; lastT = 0.0
    }
}
