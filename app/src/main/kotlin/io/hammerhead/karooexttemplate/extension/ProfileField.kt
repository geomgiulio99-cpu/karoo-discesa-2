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
        // Colori presi dalla schermata del live segment nativo del Karoo 3.
        val ORANGE = 0xFFF7891F.toInt()
        val PEACH = 0xFFFCB98C.toInt()
        val YELLOW = 0xFFFFE629.toInt()
        val INK = 0xFF111111.toInt()
        val WIN = 0xFF1E9E3A.toInt()
        val LOSE = 0xFFD32F2F.toInt()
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
        // Il campo basso della pagina mappa dice la sua altezza al riquadro
        // delle medie, che si appoggia subito sopra.
        if (!config.preview && fullH < fullW * 0.9) ext.tracker.fieldH = fullH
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
            drawLapAvg(cv, w, h, t.lapShownKmh())
            return
        }
        val hasKom = seg.komSec > 0.0
        val ghost = if (hasKom) komFracAt(seg, t.viewJoin, t.viewElapsed) else -1.0
        drawProfile(cv, w, h, seg.elev, seg.lengthM, t.viewFrac, ghost,
            if (hasKom && t.deltaText != "--") t.delta else Double.NaN, t.viewElapsed,
            t.myAvgText, if (hasKom) t.needText else "--")
        // Segmento finito: per i 15 s del risultato, riquadro col verdetto.
        if (t.holding && !t.active && hasKom && t.deltaText != "--") {
            drawResult(cv, w, h, t.delta, seg.komSec)
        }
    }

    /** Risultato finale: distacco in grande, sotto il proprio tempo e quello del KOM. */
    private fun drawResult(cv: Canvas, w: Int, h: Int, delta: Double, komSec: Double) {
        val win = delta < 0.0
        val ts = Math.min(h * 0.13f, w * 0.062f)
        val bw = w * 0.78f
        val bh = h * 0.72f
        val l = (w - bw) / 2f
        val t = (h - bh) / 2f
        val box = Paint(Paint.ANTI_ALIAS_FLAG)
        box.color = INK
        cv.drawRoundRect(l - 3f, t - 3f, l + bw + 3f, t + bh + 3f, ts, ts, box)
        box.color = if (win) WIN else LOSE
        cv.drawRoundRect(l, t, l + bw, t + bh, ts, ts, box)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.DEFAULT_BOLD
        val cx = w / 2f
        p.textSize = ts * 0.95f
        cv.drawText(if (win) "NUOVO KOM" else "KOM NON PRESO", cx, t + bh * 0.25f, p)
        val sec = Math.round(Math.abs(delta)).toInt()
        val d = if (sec >= 60) String.format(java.util.Locale.US, "%d:%02d", sec / 60, sec % 60)
                else "${sec}s"
        p.textSize = ts * 2.1f
        cv.drawText((if (win) "-" else "+") + d, cx, t + bh * 0.64f, p)
        p.typeface = Typeface.DEFAULT
        p.textSize = ts * 0.85f
        val mine = komSec + delta
        cv.drawText("Io " + fmtMinSec(mine) + "   KOM " + fmtMinSec(komSec), cx, t + bh * 0.9f, p)
    }

    /** Anteprima nell'editor delle pagine: un profilo d'esempio. */
    private fun drawPreview(cv: Canvas, w: Int, h: Int) {
        val e = DoubleArray(101) { i ->
            val x = i / 100.0
            550.0 - 180.0 * x - 12.0 * Math.sin(x * 9.0) + 8.0 * Math.cos(x * 23.0)
        }
        drawProfile(cv, w, h, e, 3400.0, 0.42, 0.47, 9.0, 52.0, "34.6", "35.8", true)
    }

    /**
     * Fuori dal segmento: la media del giro in corso, come faceva il campo
     * Distacco KOM. Il giro viene segnato all'ingresso di ogni segmento.
     */
    private fun drawLapAvg(cv: Canvas, w: Int, h: Int, lap: Double) {
        cv.drawColor(Color.BLACK)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.textAlign = Paint.Align.CENTER
        p.color = Color.WHITE
        p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = Math.min(h * 0.42f, w * 0.2f)
        val label = if (lap >= 0) String.format("%.1f", lap) else "--"
        val y = h * 0.5f + p.textSize * 0.3f
        cv.drawText(label, w / 2f, y, p)
        p.typeface = Typeface.DEFAULT
        p.color = 0xFFBBBBBB.toInt()
        p.textSize = Math.min(h * 0.12f, w * 0.06f)
        cv.drawText("km/h giro", w / 2f, y + p.textSize * 1.6f, p)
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

    /**
     * Stessa impaginazione del live segment nativo del Karoo 3: fondo arancio,
     * profilo pieno color pesca con bordo nero, parte gia' fatta in giallo fino
     * al proprio segnalino, traguardo a scacchi. In alto il proprio pallino al
     * centro e la pastiglia del KOM a destra se e' davanti ("9s ->"), a sinistra
     * se e' dietro ("13s <-"). In basso km fatti, tempo nel segmento, km che
     * mancano.
     */
    private fun drawProfile(
        cv: Canvas, w: Int, h: Int, elev: DoubleArray, lengthM: Double,
        frac: Double, ghost: Double, delta: Double, elapsed: Double,
        myAvg: String, needAvg: String, preview: Boolean = false
    ) {
        val f = clamp(frac)
        cv.drawColor(ORANGE)
        val ts = Math.min(h * 0.13f, w * 0.062f)
        val txt = Paint(Paint.ANTI_ALIAS_FLAG)
        txt.textSize = ts
        txt.color = INK

        // Riga del distacco alta: in discesa va letta con un'occhiata.
        // Pagina intera (campo piu' alto che largo, o quasi): le due medie
        // vanno in cima sopra a tutto, la riga del distacco sotto, e il grafico
        // scende fino in fondo allo schermo. Nel campo basso della pagina mappa
        // le medie restano sul grafico, a sinistra del traguardo.
        val tall = h >= w * 0.9f
        // Nel campo basso della pagina mappa ogni pixel va al grafico: riga del
        // distacco piu' stretta e scritte in basso sopra il riempimento.
        val rowH = if (tall) ts * 3.0f else ts * 2.35f
        val medTs = ts * 1.45f
        // In cima il Karoo sovrappone le sue strisce (GPS, svolte): le medie
        // partono sotto quell'altezza, ~8% della pagina.
        val topPad = if (tall) h * 0.08f else 0f
        val rowTop = if (tall) topPad + medTs * 2.75f else 0f
        val rowBot = rowTop + rowH
        val textY = h - ts * 0.45f
        // Profilo alto: dalla riga del distacco fin sopra le scritte in basso.
        val top = rowBot + ts * 0.15f
        val bottom = if (tall) h - ts * 1.55f else h - ts * 0.6f
        val finishX = w - ts * 0.9f

        // Profilo: se manca la quota, una retta in discesa al suo posto.
        val e = if (elev.size >= 2) elev else doubleArrayOf(1.0, 0.0)
        var lo = e[0]; var hi = e[0]
        for (v in e) { if (v < lo) lo = v; if (v > hi) hi = v }
        if (hi - lo < 30.0) { val m = (hi + lo) / 2; lo = m - 15.0; hi = m + 15.0 }
        val n = e.size
        fun xAtF(fr: Double) = finishX * fr.toFloat()
        fun yAt(v: Double) = (bottom - (bottom - top) * ((v - lo) / (hi - lo))).toFloat()
        val outline = Path()
        outline.moveTo(0f, yAt(e[0]))
        for (i in 0 until n) outline.lineTo(xAtF(i.toDouble() / (n - 1)), yAt(e[i]))
        outline.lineTo(w.toFloat(), yAt(e[n - 1]))
        val area = Path(outline)
        area.lineTo(w.toFloat(), h.toFloat())
        area.lineTo(0f, h.toFloat())
        area.close()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        fill.color = PEACH
        cv.drawPath(area, fill)

        // Parte gia' fatta in giallo, fino alla propria posizione.
        val meX = xAtF(f)
        cv.save()
        cv.clipRect(0f, 0f, meX, h.toFloat())
        fill.color = YELLOW
        cv.drawPath(area, fill)
        cv.restore()

        val line = Paint(Paint.ANTI_ALIAS_FLAG)
        line.color = INK
        line.style = Paint.Style.STROKE
        line.strokeWidth = Math.max(2f, h / 70f)
        line.strokeJoin = Paint.Join.ROUND
        cv.drawPath(outline, line)

        // Traguardo a scacchi.
        val sq = Math.max(3f, h / 45f)
        val chk = Paint()
        var yy = rowBot + ts * 0.4f
        var k = 0
        while (yy < bottom + sq) {
            chk.color = if (k % 2 == 0) INK else Color.WHITE
            cv.drawRect(finishX - sq, yy, finishX, yy + sq, chk)
            chk.color = if (k % 2 == 0) Color.WHITE else INK
            cv.drawRect(finishX, yy, finishX + sq, yy + sq, chk)
            yy += sq; k++
        }

        // Segnalini sul profilo: il KOM sopra la linea, io con l'asta.
        val r = Math.max(6f, ts * 0.62f)
        if (ghost in 0.0..1.0) {
            val gx = xAtF(ghost)
            drawKomBadge(cv, gx, yAt(elevAt(e, ghost)) - r * 1.6f, r)
        }
        val meY = yAt(elevAt(e, f))
        val pole = Paint(Paint.ANTI_ALIAS_FLAG)
        pole.color = INK
        pole.strokeWidth = Math.max(2f, h / 80f)
        cv.drawLine(meX, meY, meX, h.toFloat(), pole)
        drawMe(cv, meX, meY, r)

        // Riga in alto: io al centro, il KOM a destra se davanti, a sinistra se dietro.
        val cy = rowTop + rowH / 2f + ts * 0.1f
        val cx = w / 2f
        drawMe(cv, cx, cy, r)
        if (!delta.isNaN()) {
            val sec = Math.round(Math.abs(delta)).toInt()
            val s = if (sec >= 60) String.format(java.util.Locale.US, "%d:%02d", sec / 60, sec % 60)
                    else "${sec}s"
            val ahead = delta > 0.0 // il KOM e' davanti
            val pillH = rowH * 0.88f
            val gap = r * 1.6f
            val pill = Paint(Paint.ANTI_ALIAS_FLAG)
            // Verde se sono in vantaggio sul KOM, rosso se sono in ritardo.
            pill.color = if (ahead) LOSE else WIN
            val l = if (ahead) cx + gap else r * 0.4f
            val rr = if (ahead) w - r * 0.4f else cx - gap
            cv.drawRoundRect(l, cy - pillH / 2, rr, cy + pillH / 2, pillH / 2, pillH / 2, pill)
            drawKomBadge(cv, l + pillH / 2, cy, pillH * 0.36f)
            txt.textAlign = Paint.Align.RIGHT
            txt.typeface = Typeface.DEFAULT_BOLD
            txt.color = Color.WHITE
            // Il numero riempie la pastiglia; si restringe solo se non ci sta.
            val label = if (ahead) "$s→" else "$s←"
            val room = (rr - pillH * 0.25f) - (l + pillH * 0.95f)
            txt.textSize = pillH * 0.78f
            val lw = txt.measureText(label)
            if (lw > room && lw > 0f) txt.textSize *= room / lw
            cv.drawText(label, rr - pillH * 0.25f, cy + txt.textSize * 0.36f, txt)
            txt.textSize = ts
            txt.typeface = Typeface.DEFAULT
            txt.color = INK
        }

        // In alto a destra sopra il grafico, una sopra l'altra: la propria
        // media nel segmento e quella da tenere per prendere il KOM. In discesa
        // il profilo li' e' basso, quindi lo spazio e' libero.
        if (tall) {
            // In cima, a destra, una sopra l'altra.
            val lab = Paint(Paint.ANTI_ALIAS_FLAG)
            lab.typeface = Typeface.DEFAULT_BOLD
            lab.textSize = medTs
            lab.textAlign = Paint.Align.RIGHT
            val vx = w - ts * 0.5f
            val y1 = topPad + medTs * 1.15f
            val y2 = y1 + medTs * 1.25f
            lab.color = INK
            cv.drawText("MEDIA $myAvg", vx, y1, lab)
            lab.color = if (delta.isNaN() || needAvg == "--") INK
                        else if (delta > 0.0) LOSE else WIN
            cv.drawText("PER KOM $needAvg", vx, y2, lab)
        } else if (!ext.tracker.overlayOn || preview) {
            // Campo basso della pagina mappa: le medie stanno nella riga in alto,
            // nella meta' libera dalla pastiglia del distacco (a sinistra se il
            // KOM e' davanti, a destra se e' dietro). Il grafico resta libero.
            // Riquadro nero a se', in cima: staccato dal resto e ben leggibile.
            val lab = Paint(Paint.ANTI_ALIAS_FLAG)
            lab.typeface = Typeface.DEFAULT_BOLD
            val pillH = rowH * 0.88f
            lab.textSize = pillH * 0.42f
            val komAhead = !delta.isNaN() && delta > 0.0
            val l1 = "MEDIA $myAvg"
            val l2 = "PER KOM $needAvg"
            val pad = lab.textSize * 0.45f
            val half = w / 2f - r * 1.9f
            var tw = Math.max(lab.measureText(l1), lab.measureText(l2))
            if (tw + pad * 2 > half && tw > 0f) {
                lab.textSize *= (half - pad * 2) / tw
                tw = Math.max(lab.measureText(l1), lab.measureText(l2))
            }
            val bw = tw + pad * 2
            val bl = if (komAhead) r * 0.4f else w - r * 0.4f - bw
            val bt = cy - pillH / 2
            val bb = cy + pillH / 2
            val box = Paint(Paint.ANTI_ALIAS_FLAG)
            box.color = INK
            cv.drawRoundRect(bl, bt, bl + bw, bb, pillH * 0.25f, pillH * 0.25f, box)
            lab.textAlign = Paint.Align.LEFT
            val y1 = cy - lab.textSize * 0.12f
            val y2 = y1 + lab.textSize * 1.08f
            lab.color = Color.WHITE
            cv.drawText(l1, bl + pad, y1, lab)
            lab.color = if (delta.isNaN() || needAvg == "--") Color.WHITE
                        else if (delta > 0.0) 0xFFFF6B6B.toInt() else 0xFF5BE07A.toInt()
            cv.drawText(l2, bl + pad, y2, lab)
        }

        // In basso: km fatti, tempo nel segmento, km che mancano.
        txt.textAlign = Paint.Align.LEFT
        drawKm(cv, txt, kmNum(lengthM * f), ts * 0.3f, textY, ts, false)
        val tt = fmtSeg(elapsed)
        txt.textSize = ts
        val pillW = txt.measureText(tt) + ts * 1.1f
        val pillH = ts * 1.4f
        val pb = Paint(Paint.ANTI_ALIAS_FLAG)
        pb.color = INK
        val pcy = textY - ts * 0.36f
        cv.drawRoundRect(cx - pillW / 2, pcy - pillH / 2, cx + pillW / 2, pcy + pillH / 2,
            pillH / 2, pillH / 2, pb)
        txt.color = Color.WHITE
        txt.textAlign = Paint.Align.CENTER
        cv.drawText(tt, cx, textY, txt)
        txt.color = INK
        drawKm(cv, txt, "-" + kmNum(lengthM * (1.0 - f)), w - ts * 0.3f, textY, ts, true)
    }

    /** Numero grande e "KM" piccolo accanto, come nel nativo. */
    private fun drawKm(cv: Canvas, p: Paint, num: String, x: Float, y: Float, ts: Float, alignRight: Boolean) {
        p.textAlign = Paint.Align.LEFT
        p.textSize = ts * 1.15f
        val nw = p.measureText(num)
        p.textSize = ts * 0.7f
        val kw = p.measureText("KM")
        // Pastiglia nera come quella del tempo: si legge anche sopra il profilo.
        val pad = ts * 0.5f
        val x0 = if (alignRight) x - pad - nw - kw else x + pad
        val cy = y - ts * 0.36f
        val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        bg.color = INK
        val ph = ts * 1.4f
        cv.drawRoundRect(x0 - pad, cy - ph / 2, x0 + nw + kw + pad, cy + ph / 2, ph / 2, ph / 2, bg)
        val old = p.color
        p.color = Color.WHITE
        p.textSize = ts * 1.15f
        cv.drawText(num, x0, y, p)
        p.textSize = ts * 0.7f
        cv.drawText("KM", x0 + nw, y, p)
        p.textSize = ts
        p.color = old
    }

    /** Il proprio segnalino: pallino giallo con anello nero. */
    private fun drawMe(cv: Canvas, x: Float, y: Float, r: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = INK
        cv.drawCircle(x, y, r, p)
        p.color = YELLOW
        cv.drawCircle(x, y, r * 0.55f, p)
    }

    /** Il segnalino del KOM: tondo nero con la corona bianca. */
    private fun drawKomBadge(cv: Canvas, x: Float, y: Float, r: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = INK
        cv.drawCircle(x, y, r, p)
        val c = Path()
        val cw = r * 1.15f
        val ch = r * 0.75f
        val l = x - cw / 2; val rr = x + cw / 2
        val b = y + ch / 2; val t = y - ch / 2
        c.moveTo(l, b)
        c.lineTo(l, t)
        c.lineTo(l + cw * 0.27f, y - ch * 0.05f)
        c.lineTo(x, t - ch * 0.2f)
        c.lineTo(rr - cw * 0.27f, y - ch * 0.05f)
        c.lineTo(rr, t)
        c.lineTo(rr, b)
        c.close()
        p.color = Color.WHITE
        cv.drawPath(c, p)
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

/** Km come nel nativo: ".56" sotto il chilometro, "2.19" sopra. */
fun kmNum(m: Double): String {
    val km = if (m < 0.0) 0.0 else m / 1000.0
    val t = String.format(java.util.Locale.US, "%.2f", km)
    return if (t.startsWith("0.")) t.substring(1) else t
}

/** Tempo nel segmento come nel nativo: "52s", poi "1:05". */
fun fmtSeg(sec: Double): String {
    val s = if (sec < 0.0) 0 else Math.round(sec).toInt()
    return if (s < 60) "${s}s" else String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60)
}

/** Tempo sempre come m:ss, per il riquadro del risultato. */
fun fmtMinSec(sec: Double): String {
    val s = if (sec < 0.0) 0 else Math.round(sec).toInt()
    return String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60)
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
