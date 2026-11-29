package io.hammerhead.karooexttemplate.extension

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.widget.RemoteViews
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.internal.Emitter
import io.hammerhead.karooext.internal.ViewEmitter
import io.hammerhead.karooext.models.DataPoint
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.UpdateGraphicConfig
import io.hammerhead.karooext.models.ViewConfig
import io.hammerhead.karooexttemplate.R

/**
 * Campo grafico "Profilo discesa": il profilo altimetrico del segmento in corso,
 * colorato per pendenza come quello delle salite del Karoo, con la propria
 * posizione e il fantasma del KOM (dove sarebbe il recordman allo stesso tempo).
 *
 * Il disegno e' una bitmap passata via RemoteViews: viene fatta piccola (al
 * massimo PROFILE_MAX_W px di larghezza) e allargata dall'ImageView, perche'
 * una bitmap a piena risoluzione due volte al secondo pesa troppo sul binder.
 */
class DescentProfileType(
    private val ext: TemplateExtension,
    extension: String
) : DataTypeImpl(extension, "descent-profile") {

    companion object {
        const val PROFILE_MAX_W = 320
    }

    override fun startStream(emitter: Emitter<StreamState>) {
        var run = true
        Thread {
            while (run) {
                try {
                    val t = ext.tracker
                    // Valore numerico: metri di dislivello che mancano alla fine.
                    val seg = t.viewSeg
                    val v = if (seg != null && seg.elev.size >= 2)
                        remainingDrop(seg.elev, t.viewFrac) else 0.0
                    emitter.onNext(
                        StreamState.Streaming(
                            DataPoint(dataTypeId, mapOf(DataType.Field.SINGLE to v))
                        )
                    )
                } catch (e: Exception) { }
                try { Thread.sleep(1000) } catch (e: Exception) { }
            }
        }.start()
        emitter.setCancellable { run = false }
    }

    override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
        emitter.onNext(UpdateGraphicConfig(showHeader = false))
        val fullW = Math.max(60, config.viewSize.first)
        val fullH = Math.max(40, config.viewSize.second)
        val k = if (fullW > PROFILE_MAX_W) PROFILE_MAX_W.toFloat() / fullW else 1f
        val w = Math.max(60, (fullW * k).toInt())
        val h = Math.max(30, (fullH * k).toInt())
        var run = true
        Thread {
            while (run) {
                try {
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
                    val cv = Canvas(bmp)
                    if (config.preview) drawPreview(cv, w, h) else drawLive(cv, w, h)
                    val rv = RemoteViews(context.packageName, R.layout.field_profile)
                    rv.setImageViewBitmap(R.id.field_profile_img, bmp)
                    emitter.updateView(rv)
                } catch (e: Exception) { }
                try { Thread.sleep(1000) } catch (e: Exception) { }
            }
        }.start()
        emitter.setCancellable { run = false }
    }

    private fun drawLive(cv: Canvas, w: Int, h: Int) {
        val t = ext.tracker
        val seg = t.viewSeg
        if (seg == null) {
            drawIdle(cv, w, h, t.nearestName, t.nearestDist)
            return
        }
        val ghost = if (seg.komSec > 0.0) komFracAt(seg, t.viewJoin, t.viewElapsed) else -1.0
        val delta = if (seg.komSec > 0.0 && t.deltaText != "--") t.deltaText else ""
        drawProfile(cv, w, h, seg.elev, seg.lengthM, t.viewFrac, ghost, delta, t.ahead,
            t.komAvgText, t.myAvgText)
    }

    /** Anteprima nell'editor delle pagine: un profilo d'esempio. */
    private fun drawPreview(cv: Canvas, w: Int, h: Int) {
        val e = DoubleArray(101) { i ->
            val x = i / 100.0
            550.0 - 180.0 * x - 12.0 * Math.sin(x * 9.0) + 8.0 * Math.cos(x * 23.0)
        }
        drawProfile(cv, w, h, e, 3400.0, 0.42, 0.47, "-3", true, "34.2", "34.6")
    }

    private fun drawIdle(cv: Canvas, w: Int, h: Int, name: String, dist: Double) {
        cv.drawColor(Color.BLACK)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFFBBBBBB.toInt()
        p.textSize = Math.min(h * 0.16f, w * 0.07f)
        p.textAlign = Paint.Align.CENTER
        if (name.isEmpty() || dist < 0) {
            cv.drawText("Profilo discesa", w / 2f, h / 2f, p)
            return
        }
        cv.drawText("Prossima discesa", w / 2f, h * 0.36f, p)
        p.color = Color.WHITE
        p.typeface = Typeface.DEFAULT_BOLD
        cv.drawText(ellipsize(name, p, w * 0.94f), w / 2f, h * 0.58f, p)
        p.typeface = Typeface.DEFAULT
        p.color = 0xFFFF9800.toInt()
        cv.drawText(fmtKm(dist) + " km", w / 2f, h * 0.80f, p)
    }

    private fun drawProfile(
        cv: Canvas, w: Int, h: Int, elev: DoubleArray, lengthM: Double,
        frac: Double, ghost: Double, delta: String, ahead: Boolean,
        komAvg: String, myAvg: String
    ) {
        cv.drawColor(Color.BLACK)
        val txt = Paint(Paint.ANTI_ALIAS_FLAG)
        val ts = Math.min(h * 0.16f, w * 0.07f)
        txt.textSize = ts
        val top = ts * 1.55f
        val bottom = h - 2f
        val f = clamp(frac)
        val base = ts * 1.15f

        // Riga in alto, gli stessi numeri del campo Distacco KOM:
        // media del KOM (bianco), propria media (azzurro), distacco (verde/rosso).
        txt.textAlign = Paint.Align.LEFT
        txt.color = Color.WHITE
        cv.drawText("KOM $komAvg", 2f, base, txt)
        txt.color = 0xFF4FC3F7.toInt()
        cv.drawText("Io $myAvg", w * 0.37f, base, txt)
        if (delta.isNotEmpty()) {
            txt.textAlign = Paint.Align.RIGHT
            txt.typeface = Typeface.DEFAULT_BOLD
            txt.textSize = ts * 1.25f
            txt.color = if (ahead) 0xFF33CC33.toInt() else 0xFFFF4444.toInt()
            cv.drawText(delta, w - 2f, base + ts * 0.1f, txt)
            txt.typeface = Typeface.DEFAULT
            txt.textSize = ts
        }
        val remKm = fmtKm(lengthM * (1.0 - f)) + " km"
        val remDrop = if (elev.size >= 2) "-" + Math.round(remainingDrop(elev, f)) + " m" else ""

        if (elev.size < 2) {
            // Profilo non ancora scaricato: barra di avanzamento al suo posto.
            val p = Paint()
            p.color = 0xFF333333.toInt()
            val y = (top + bottom) / 2f
            cv.drawRect(0f, y - 6f, w.toFloat(), y + 6f, p)
            p.color = 0xFFFF9800.toInt()
            cv.drawRect(0f, y - 6f, (w * f).toFloat(), y + 6f, p)
            txt.color = 0xFF888888.toInt()
            txt.textAlign = Paint.Align.CENTER
            txt.textSize = ts * 0.8f
            cv.drawText("profilo in arrivo con la prossima sincronizzazione", w / 2f, bottom - 2f, txt)
            txt.textAlign = Paint.Align.RIGHT
            txt.color = 0xFFDDDDDD.toInt()
            cv.drawText(remKm, w - 3f, top + ts * 0.8f, txt)
            drawMarker(cv, (w * f).toFloat(), y, h)
            return
        }

        var lo = elev[0]; var hi = elev[0]
        for (v in elev) { if (v < lo) lo = v; if (v > hi) hi = v }
        // Mai schiacciare un profilo quasi piatto su tutta l'altezza.
        if (hi - lo < 30.0) { val m = (hi + lo) / 2; lo = m - 15.0; hi = m + 15.0 }
        val pad = (hi - lo) * 0.08
        lo -= pad; hi += pad
        val n = elev.size
        fun xAt(i: Int) = (w - 1f) * i / (n - 1)
        fun yAt(v: Double) = (bottom - (bottom - top) * ((v - lo) / (hi - lo))).toFloat()

        val stepM = if (lengthM > 0.0) lengthM / (n - 1) else 34.0
        val posX = (w - 1f) * f.toFloat()
        val fill = Paint()
        fill.style = Paint.Style.FILL
        // Pendenza su una finestra di ~200 m: tratto per tratto (passo ~1% della
        // lunghezza) il rumore dell'altimetria Strava faceva un arcobaleno a
        // righine. Cosi' i colori vengono a blocchi, come sul profilo salite.
        val half = Math.max(1, Math.round(100.0 / stepM).toInt())
        for (i in 0 until n - 1) {
            val a = Math.max(0, i - half + 1)
            val b = Math.min(n - 1, i + half)
            val g = Math.abs(elev[b] - elev[a]) / (stepM * (b - a)) * 100.0
            var c = gradeColor(g)
            val x0 = xAt(i); val x1 = xAt(i + 1)
            // Il tratto gia' percorso si spegne, come sul profilo delle salite.
            if (x1 <= posX) c = dim(c)
            fill.color = c
            val path = Path()
            path.moveTo(x0, bottom)
            path.lineTo(x0, yAt(elev[i]))
            path.lineTo(x1 + 0.6f, yAt(elev[i + 1]))
            path.lineTo(x1 + 0.6f, bottom)
            path.close()
            cv.drawPath(path, fill)
        }
        val line = Paint(Paint.ANTI_ALIAS_FLAG)
        line.color = Color.WHITE
        line.style = Paint.Style.STROKE
        line.strokeWidth = Math.max(1.5f, h / 90f)
        val outline = Path()
        outline.moveTo(xAt(0), yAt(elev[0]))
        for (i in 1 until n) outline.lineTo(xAt(i), yAt(elev[i]))
        cv.drawPath(outline, line)

        // Fantasma del KOM: dove sarebbe il recordman allo stesso tempo.
        if (ghost in 0.0..1.0) {
            val gx = (w - 1f) * ghost.toFloat()
            val gy = yAt(elevAt(elev, ghost))
            val gp = Paint(Paint.ANTI_ALIAS_FLAG)
            gp.color = 0xFFFFD600.toInt()
            gp.style = Paint.Style.STROKE
            gp.strokeWidth = Math.max(2f, h / 60f)
            cv.drawCircle(gx, gy, Math.max(4f, h / 22f), gp)
        }
        drawMarker(cv, posX, yAt(elevAt(elev, f)), h)

        // Km e metri che mancano nell'angolo in alto a destra del grafico: in
        // discesa il profilo scende verso destra, quindi li' e' sempre vuoto.
        txt.textAlign = Paint.Align.RIGHT
        txt.textSize = ts * 0.9f
        txt.color = 0xFFDDDDDD.toInt()
        cv.drawText(remKm, w - 3f, top + ts * 0.95f, txt)
        txt.color = 0xFFAAAAAA.toInt()
        cv.drawText(remDrop, w - 3f, top + ts * 1.95f, txt)
    }

    private fun drawMarker(cv: Canvas, x: Float, y: Float, h: Int) {
        val r = Math.max(4f, h / 18f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.BLACK
        cv.drawCircle(x, y, r + 2f, p)
        p.color = 0xFF4FC3F7.toInt()
        cv.drawCircle(x, y, r, p)
    }

    private fun ellipsize(s: String, p: Paint, maxW: Float): String {
        if (p.measureText(s) <= maxW) return s
        var e = s
        while (e.length > 1 && p.measureText("$e…") > maxW) e = e.dropLast(1)
        return "$e…"
    }
}

private fun clamp(f: Double) = if (f < 0.0) 0.0 else if (f > 1.0) 1.0 else f

/** Quota interpolata a una frazione del segmento. */
fun elevAt(elev: DoubleArray, frac: Double): Double {
    if (elev.isEmpty()) return 0.0
    if (elev.size == 1) return elev[0]
    val x = clamp(frac) * (elev.size - 1)
    var i = Math.floor(x).toInt()
    if (i > elev.size - 2) i = elev.size - 2
    return elev[i] + (elev[i + 1] - elev[i]) * (x - i)
}

/** Metri di quota che restano da scendere fino alla fine (mai negativi). */
fun remainingDrop(elev: DoubleArray, frac: Double): Double {
    if (elev.size < 2) return 0.0
    val d = elevAt(elev, frac) - elev[elev.size - 1]
    return if (d > 0.0) d else 0.0
}

/**
 * Dove sarebbe il KOM dopo [elapsed] secondi dal punto di aggancio, secondo lo
 * stesso modello di ritmo usato per il distacco (expectedFrac).
 */
fun komFracAt(d: Descent, join: Double, elapsed: Double): Double {
    if (d.komSec <= 0.0) return -1.0
    val base = expectedFrac(d.curve, join)
    val target = base + elapsed / d.komSec
    if (target >= 1.0) return 1.0
    var lo = clamp(join)
    var hi = 1.0
    for (k in 0 until 30) {
        val mid = (lo + hi) / 2
        if (expectedFrac(d.curve, mid) < target) lo = mid else hi = mid
    }
    return (lo + hi) / 2
}

/** Stessi gradini di colore del profilo salite del Karoo, sulla pendenza assoluta. */
fun gradeColor(g: Double): Int = when {
    g < 3.0 -> 0xFF4CAF50.toInt()
    g < 6.0 -> 0xFFFFEB3B.toInt()
    g < 9.0 -> 0xFFFF9800.toInt()
    g < 12.0 -> 0xFFF44336.toInt()
    else -> 0xFFB71C1C.toInt()
}

private fun dim(c: Int): Int {
    val r = (Color.red(c) * 0.35).toInt()
    val g = (Color.green(c) * 0.35).toInt()
    val b = (Color.blue(c) * 0.35).toInt()
    return Color.rgb(r, g, b)
}
