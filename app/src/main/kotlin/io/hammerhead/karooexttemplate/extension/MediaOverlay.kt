package io.hammerhead.karooexttemplate.extension

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Riquadro con MEDIA e KOM sopra la mappa, staccato dalla fascia del
 * grafico (Giulio, 01/12/2026). Le estensioni Karoo non possono disegnare sulla
 * mappa, quindi e' una finestra Android "sopra le altre app": serve il permesso
 * SYSTEM_ALERT_WINDOW, dato una volta via adb:
 *   adb shell appops set io.hammerhead.karooexttemplate SYSTEM_ALERT_WINDOW allow
 * Senza permesso non compare e le medie tornano dentro la fascia.
 *
 * Si vede solo dentro una discesa (mai su salite e pianeggianti) e nei 15 s
 * del risultato. Sta in basso a
 * destra, subito sopra il campo "Profilo discesa": l'altezza del campo la
 * comunica il campo stesso (tracker.fieldH).
 *
 * Stretto e attaccato al bordo destro (Giulio, 16/12/2026): la freccia della
 * posizione sta al centro della mappa (x = 240 su 480) e il riquadro largo la
 * copriva. Etichette piccole, numeri grandi come prima.
 */
class MediaOverlay(private val ctx: Context, private val t: DescentTracker) {

    companion object { const val NAV_LIFT = 76 }

    private val main = Handler(Looper.getMainLooper())
    private val wm by lazy { ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager }
    private var box: LinearLayout? = null
    private var l1: TextView? = null
    private var l2: TextView? = null
    private var shownY = -1
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        main.post(tick)
    }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
        main.post { hide() }
    }

    private val tick = object : Runnable {
        override fun run() {
            try { update() } catch (e: Exception) { }
            if (running) main.postDelayed(this, 500)
        }
    }

    private fun allowed(): Boolean = try { Settings.canDrawOverlays(ctx) } catch (e: Exception) { false }

    private fun update() {
        val ok = allowed()
        t.overlayOn = ok
        // Solo nelle discese (Giulio, 06/12/2026): sulle salite col live nativo
        // del Karoo il riquadro compariva sopra la sua schermata e confondeva.
        val show = ok && (t.active || t.holding) && t.viewSeg?.isDescent == true
        if (!show) { hide(); return }
        // Subito sopra il campo: altezza del campo piu' un piccolo stacco.
        // Con la navigazione (punto o traccia) il Karoo mette freccia e barra
        // sotto la striscia e la alza di ~75 px: il riquadro ci restava sopra e
        // copriva il grafico. Misurato sulla foto di Giulio del 12/12/2026.
        val base = if (t.fieldH > 0) t.fieldH else 200
        val y = if (t.navigating) base + NAV_LIFT + 4 else base + 14
        if (box == null || y != shownY) { hide(); create(y) }
        l1?.text = t.myAvgText
        // KOM: la media tenuta dal detentore (lunghezza / tempo del KOM), fissa
        // per tutto il segmento. Giulio non vuole la media "da tenere" che cambia.
        l2?.text = t.komAvgText
        l2?.setTextColor(
            if (t.komAvgText == "--" || t.deltaText == "--") Color.WHITE
            else if (t.delta > 0.0) 0xFFFF6B6B.toInt() else 0xFF5BE07A.toInt()
        )
    }

    private fun create(y: Int) {
        val b = LinearLayout(ctx)
        b.orientation = LinearLayout.VERTICAL
        b.setPadding(12, 8, 12, 9)
        val bg = GradientDrawable()
        bg.setColor(0xF0111111.toInt())
        bg.cornerRadius = 16f
        bg.setStroke(3, 0xFFF7891F.toInt())
        b.background = bg
        fun text(sp: Float): TextView {
            val tv = TextView(ctx)
            tv.setTextColor(Color.WHITE)
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            tv.typeface = Typeface.DEFAULT_BOLD
            tv.includeFontPadding = false
            tv.maxLines = 1
            return tv
        }
        // Una riga: etichetta piccola a sinistra, numero grande a destra.
        // Larghezze minime fisse: il riquadro non balla quando cambiano le cifre.
        fun row(label: String): TextView {
            val r = LinearLayout(ctx)
            r.orientation = LinearLayout.HORIZONTAL
            r.gravity = Gravity.CENTER_VERTICAL
            val n = text(10f)
            n.text = label
            n.minWidth = 66
            val v = text(21f)
            v.gravity = Gravity.END
            v.minWidth = 78
            r.addView(n)
            r.addView(v)
            b.addView(r)
            return v
        }
        val a = row("MEDIA")
        val c = row("KOM")
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.BOTTOM or Gravity.END
        lp.x = 4
        lp.y = y
        wm.addView(b, lp)
        box = b; l1 = a; l2 = c; shownY = y
    }

    private fun hide() {
        val b = box ?: return
        try { wm.removeView(b) } catch (e: Exception) { }
        box = null; l1 = null; l2 = null; shownY = -1
    }
}
