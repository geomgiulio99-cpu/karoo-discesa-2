package io.hammerhead.karooexttemplate.extension

import android.content.Context
import android.view.View
import android.widget.RemoteViews
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.extension.KarooExtension
import io.hammerhead.karooext.internal.Emitter
import io.hammerhead.karooext.internal.ViewEmitter
import io.hammerhead.karooext.models.DataPoint
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.MapEffect
import io.hammerhead.karooext.models.MarkLap
import io.hammerhead.karooext.models.OnLocationChanged
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.OnStreamState
import io.hammerhead.karooext.models.PlayBeepPattern
import io.hammerhead.karooext.models.RideState
import io.hammerhead.karooext.models.ShowPolyline
import io.hammerhead.karooext.models.ShowSymbols
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.Symbol
import io.hammerhead.karooext.models.SystemNotification
import io.hammerhead.karooext.models.UpdateGraphicConfig
import io.hammerhead.karooext.models.ViewConfig
import io.hammerhead.karooexttemplate.R
import org.json.JSONArray

data class Descent(
    val name: String,
    val lat: Double,
    val lng: Double,
    val endLat: Double,
    val endLng: Double,
    val poly: String,
    val komSec: Double,
    val lengthM: Double,
    val curve: DoubleArray,
    /** Solo le discese vengono tracciate; le altre stanno sulla mappa e basta. */
    val isDescent: Boolean = true,
    /** Quote a passo costante lungo il segmento, per il campo "Profilo discesa". */
    val elev: DoubleArray = DoubleArray(0)
)

fun parseNumbers(cs: String): DoubleArray {
    val parts = if (cs.isEmpty()) emptyList() else cs.split(",")
    if (parts.size < 2) return DoubleArray(0)
    val c = DoubleArray(parts.size)
    for (k in parts.indices) c[k] = parts[k].toDoubleOrNull() ?: return DoubleArray(0)
    return c
}

fun parseKom(s: String): Double {
    val parts = s.trim().split(":")
    return try {
        when (parts.size) {
            3 -> parts[0].toDouble() * 3600 + parts[1].toDouble() * 60 + parts[2].toDouble()
            2 -> parts[0].toDouble() * 60 + parts[1].toDouble()
            1 -> parts[0].toDouble()
            else -> 0.0
        }
    } catch (e: Exception) { 0.0 }
}

fun komAvgKmh(d: Descent): Double {
    if (d.komSec <= 0.0 || d.lengthM <= 0.0) return 0.0
    return d.lengthM / d.komSec * 3.6
}

fun expectedFrac(curve: DoubleArray, distFrac: Double): Double {
    if (curve.size < 2) return distFrac
    var f = distFrac
    if (f < 0.0) f = 0.0
    if (f > 1.0) f = 1.0
    val x = f * (curve.size - 1)
    var i = Math.floor(x).toInt()
    if (i > curve.size - 2) i = curve.size - 2
    return curve[i] + (curve[i + 1] - curve[i]) * (x - i)
}

fun fmtDelta(sec: Double): String {
    val r = Math.round(sec).toInt()
    return if (r > 0) "+$r" else r.toString()
}

fun fmtKm(meters: Double): String {
    var m = meters
    if (m < 0.0) m = 0.0
    return if (m < 1000.0) String.format(java.util.Locale.US, "%.2f", m / 1000.0)
    else String.format(java.util.Locale.US, "%.1f", m / 1000.0)
}

fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6371000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
    return r * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
}

fun projSeg(
    plat: Double, plng: Double,
    alat: Double, alng: Double,
    blat: Double, blng: Double
): DoubleArray {
    val kx = Math.cos(Math.toRadians(alat)) * 111320.0
    val ky = 110540.0
    val bx = (blng - alng) * kx
    val by = (blat - alat) * ky
    val px = (plng - alng) * kx
    val py = (plat - alat) * ky
    val len2 = bx * bx + by * by
    var t = if (len2 <= 0.0) 0.0 else (px * bx + py * by) / len2
    if (t < 0.0) t = 0.0
    if (t > 1.0) t = 1.0
    val ddx = px - bx * t
    val ddy = py - by * t
    return doubleArrayOf(Math.sqrt(ddx * ddx + ddy * ddy), t)
}

fun decodePolyline(encoded: String): List<DoubleArray> {
    val poly = ArrayList<DoubleArray>()
    try {
        var index = 0
        var lat = 0
        var lng = 0
        while (index < encoded.length) {
            var b: Int
            var shift = 0
            var result = 0
            do {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20)
            lat += if (result and 1 != 0) (result shr 1).inv() else (result shr 1)
            shift = 0
            result = 0
            do {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20)
            lng += if (result and 1 != 0) (result shr 1).inv() else (result shr 1)
            poly.add(doubleArrayOf(lat / 1e5, lng / 1e5))
        }
    } catch (e: Exception) { }
    return poly
}

/** Tutti i preferiti salvati: le discese e i segmenti che stanno solo sulla mappa. */
fun readSegments(context: Context): List<Descent> {
    val prefs = context.getSharedPreferences("karoo_discesa", Context.MODE_PRIVATE)
    val raw = prefs.getString("descents", null) ?: return emptyList()
    val out = ArrayList<Descent>()
    try {
        val arr = JSONArray(raw)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val la = o.getDouble("lat")
            val ln = o.getDouble("lng")
            val curve = parseNumbers(o.optString("curve", ""))
            out.add(
                Descent(
                    o.optString("name", "?"),
                    la, ln,
                    o.optDouble("endLat", la),
                    o.optDouble("endLng", ln),
                    o.optString("poly", ""),
                    parseKom(o.optString("kom", "0")),
                    o.optDouble("len", 0.0),
                    curve,
                    o.optBoolean("desc", true),
                    parseNumbers(o.optString("elev", ""))
                )
            )
        }
    } catch (e: Exception) { }
    return out
}

/** Solo le discese: sono le uniche che l'estensione traccia e arma. */
fun readDescents(context: Context): List<Descent> =
    readSegments(context).filter { it.isDescent }

class DescentTracker(private val ext: TemplateExtension) {

    companion object {
        const val JOIN_OFF = 40.0
        const val JOIN_FRAC = 0.25
        /** Distanza dal punto di partenza entro cui si e' "sulla linea". */
        const val START_TOL = 10.0
        const val APPROACH_RADIUS = 300.0
        const val MAX_JUMP = 80.0
        /** Quanto si aspetta il live nativo prima di subentrare. */
        const val NATIVE_WAIT = 8000L
        /** Senza aggiornamenti per questo tempo, il nativo e' considerato spento. */
        const val NATIVE_IDLE = 5000L
    }

    @Volatile var descents: List<Descent> = emptyList()
    @Volatile var active = false
    @Volatile var holding = false
    @Volatile var delta = 0.0
    @Volatile var deltaText = "--"
    @Volatile var ahead = false
    @Volatile var komAvgText = "--"
    @Volatile var myAvgText = "--"
    /** Media da tenere sul tratto che manca per chiudere nel tempo del KOM. */
    @Volatile var needText = "--"
    /** Il riquadro delle medie sopra la mappa e' attivo: il campo non le ripete. */
    @Volatile var overlayOn = false
    /** Altezza in pixel del campo "Profilo discesa" nella pagina mappa. */
    @Volatile var fieldH = 0
    // Navigazione attiva (punto o traccia): il Karoo alza la striscia bassa
    // per far posto a freccia e barra della navigazione (Giulio, 12/12/2026).
    @Volatile var navigating = false
    @Volatile var remainingText = "--"
    @Volatile var nearestDist = -1.0
    @Volatile var nearestName = ""
    @Volatile var lapAvgKmh = -1.0
    /**
     * Media "del giro" tenuta da noi: dall'ingresso nell'ultimo segmento, a GPS,
     * solo mentre l'attivita' registra e si e' in movimento. Sostituisce il
     * MarkLap, che apriva la videata dei giri sopra il campo all'ingresso.
     */
    @Volatile private var ownLap = false
    @Volatile private var ownDist = 0.0
    @Volatile private var ownSec = 0.0
    @Volatile private var recording = true
    private var odoLat = 0.0
    private var odoLng = 0.0
    private var odoMs = 0L
    /** Live Strava del Karoo spento: le salite le prendiamo subito, senza attesa. */
    @Volatile var nativeOff = false

    /** Media mostrata fuori dal segmento: la nostra dal primo segmento, prima quella del Karoo. */
    fun lapShownKmh(): Double =
        if (ownLap && ownSec > 5.0) ownDist / ownSec * 3.6 else lapAvgKmh

    private fun resetOwnLap() { ownLap = true; ownDist = 0.0; ownSec = 0.0 }
    @Volatile var simulating = false
    @Volatile var armedName: String? = null

    // Stato letto dal campo "Profilo discesa": il segmento in corso (o appena
    // chiuso, durante i 15 s di risultato), dove si e' arrivati e da quanto.
    @Volatile var viewSeg: Descent? = null
    @Volatile var viewFrac = 0.0
    @Volatile var viewJoin = 0.0
    @Volatile var viewElapsed = 0.0
    private var avgSmooth = -1.0

    private val cooldowns = HashMap<String, Long>()
    private val announced = HashMap<String, Long>()
    private val polyCache = HashMap<String, List<DoubleArray>>()
    private var lastSimSeen = 0L
    private var lastArmSeen = 0L
    private var cur: Descent? = null
    private var pts: List<DoubleArray> = emptyList()
    private var cum: DoubleArray = DoubleArray(0)
    private var polyLen = 0.0
    private var alongMax = 0.0
    private var joinFrac = 0.0
    /** Punto di aggancio: l'avanzamento vero si misura da qui, non dal fix prima. */
    private var baseAlong = 0.0
    private var startMs = 0L
    private var offTrack = 0
    private var lastProgressMs = 0L
    private var holdUntil = 0L
    private var smoothInit = false
    private var smoothVal = 0.0
    private var traveled = 0.0
    private var prevLat = 0.0
    private var prevLng = 0.0
    private var lastLat = 0.0
    private var lastLng = 0.0
    private var haveLast = false
    private var lastLocMs = 0L
    private var minToEnd = Double.MAX_VALUE
    private var confirmed = false
    private var hookMs = 0L
    /** Traccia anche i segmenti non in discesa, quelli che Hammerhead lascia fuori. */
    @Volatile var trackAll = false
    @Volatile private var nativeSeenMs = 0L
    @Volatile private var lastLapLogMs = 0L
    private var provisional = false
    private val nativeHandled = HashSet<String>()
    private var locConsumer: String? = null
    private var segConsumer: String? = null
    private var lapConsumer: String? = null
    private var navConsumer: String? = null
    private var rideConsumer: String? = null

    fun reload(context: Context) {
        try {
            val pr = context.getSharedPreferences("karoo_discesa", Context.MODE_PRIVATE)
            trackAll = pr.getBoolean("trackAll", true)
            nativeOff = pr.getBoolean("nativeOff", false)
            descents = if (trackAll) readSegments(context) else readDescents(context)
            polyCache.clear()
        } catch (e: Exception) { }
    }

    /** Il live segment nativo del Karoo sta girando in questo momento. */
    private fun nativeBusy(now: Long) = now - nativeSeenMs < NATIVE_IDLE

    private fun ptsOf(d: Descent): List<DoubleArray> {
        val c = polyCache[d.name]
        if (c != null) return c
        val p = decodePolyline(d.poly)
        polyCache[d.name] = p
        return p
    }

    /** Il rider ha scelto "Vai a" su un nostro marcatore: arma quel segmento. */
    fun onPoiChosen(poi: Symbol.POI) {
        val id = poi.id
        if (!id.startsWith("disc-")) return
        val list = descents
        if (list.isEmpty()) return
        val nm = poi.name ?: ""
        var found: Descent? = null
        val idx = id.substringAfterLast("-").toIntOrNull()
        if (idx != null && idx in list.indices && nm.contains(list[idx].name)) found = list[idx]
        if (found == null) for (d in list) if (nm.isNotEmpty() && nm.contains(d.name)) { found = d; break }
        val d = found ?: return
        armedName = d.name
        cooldowns.remove(d.name)
        announced.remove(d.name)
        ext.setArmed(d.name)
        ext.beepApproach()
        ext.notifyUser("Segmento armato", d.name)
    }

    fun start(context: Context) {
        if (locConsumer == null) {
            locConsumer = ext.karooSystem.addConsumer { loc: OnLocationChanged ->
                try { onLoc(loc.lat, loc.lng) } catch (e: Exception) { }
            }
        }
        if (lapConsumer == null) {
            lapConsumer = try {
                ext.karooSystem.addConsumer<OnStreamState>(
                    OnStreamState.StartStreaming(DataType.Type.AVERAGE_SPEED_LAP)
                ) { ev: OnStreamState ->
                    val st = ev.state
                    if (st is StreamState.Streaming) {
                        // Il campo si legge per nome: singleValue prende il primo
                        // della mappa, che con piu' di un campo non e' garantito
                        // essere quello giusto.
                        val dp = st.dataPoint
                        val v = dp.values[DataType.Field.AVERAGE_SPEED] ?: dp.singleValue
                        // Uno zero non cancella una media buona: il flusso ogni
                        // tanto ne manda uno e il campo crollava a zero per poi
                        // tornare normale. La media viene azzerata solo da noi,
                        // quando segniamo il giro all'ingresso nel segmento.
                        if (v != null && v > 0.0) {
                            // Prima c'era "if (v < 30.0) v * 3.6 else v", un
                            // indovinello sull'unita'. Se il flusso e' in km/h,
                            // ogni volta che la media attraversava i 30 il valore
                            // saltava fra 30 e 108: instabile sui segmenti lenti,
                            // apparentemente sano sulle discese veloci che restano
                            // sopra soglia. I tipi di dato del Karoo sono in unita'
                            // SI, quindi m/s, come nel file FIT.
                            lapAvgKmh = v * 3.6
                            val now = System.currentTimeMillis()
                            if (now - lastLapLogMs > 10000L) {
                                lastLapLogMs = now
                                android.util.Log.i(
                                    "DisceseKOM",
                                    "media giro grezza=" + v + " -> " + lapAvgKmh + " km/h"
                                )
                            }
                        }
                    }
                }
            } catch (e: Exception) { null }
        }
        if (segConsumer == null) {
            // Unico modo per sapere se Hammerhead sta gestendo lui un segmento:
            // il suo cronometro nativo emette valori solo mentre si e' dentro uno.
            segConsumer = try {
                ext.karooSystem.addConsumer<OnStreamState>(
                    OnStreamState.StartStreaming(DataType.Type.SEGMENT_TIME)
                ) { ev: OnStreamState ->
                    if (ev.state is StreamState.Streaming) {
                        nativeSeenMs = System.currentTimeMillis()
                    }
                }
            } catch (e: Exception) { null }
        }
        if (rideConsumer == null) {
            rideConsumer = try {
                ext.karooSystem.addConsumer { st: RideState ->
                    recording = st is RideState.Recording
                    // Attivita' nuova: la media torna quella del Karoo finche'
                    // non si entra nel primo segmento.
                    if (st is RideState.Idle) { ownLap = false; ownDist = 0.0; ownSec = 0.0 }
                }
            } catch (e: Exception) { null }
        }
        if (navConsumer == null) {
            navConsumer = try {
                ext.karooSystem.addConsumer { ev: OnNavigationState ->
                    val st = ev.state
                    navigating = st !is OnNavigationState.NavigationState.Idle
                    if (st is OnNavigationState.NavigationState.NavigatingToDestination) {
                        try { onPoiChosen(st.destination) } catch (e: Exception) { }
                    }
                }
            } catch (e: Exception) { null }
        }
        Thread {
            while (true) {
                try {
                    if (!active && !simulating) reload(context)
                    val p = context.getSharedPreferences("karoo_discesa", Context.MODE_PRIVATE)

                    val s = p.getLong("simStart", 0L)
                    if (s > 0 && s != lastSimSeen && System.currentTimeMillis() - s < 300000) {
                        lastSimSeen = s
                        val idx = p.getInt("simIdx", 0)
                        // L'app conta l'indice fra le sole discese (readDescents):
                        // con "Salite e pianeggianti" acceso descents contiene tutti
                        // i segmenti e lo stesso indice puntava a un altro segmento.
                        val list = descents.filter { it.isDescent }
                        // SIMULA SALITA passa il nome: si cerca fra tutti i segmenti.
                        val nm = p.getString("simName", null)
                        val byName = if (nm == null) null
                            else readSegments(context).firstOrNull { it.name == nm }
                        val d = byName ?: (if (idx in list.indices) list[idx] else null)
                        if (d != null) Thread { runSim(d) }.start()
                    }

                    val a = p.getLong("armedAt", 0L)
                    if (a > 0 && a != lastArmSeen) {
                        lastArmSeen = a
                        armedName = p.getString("armedName", null)
                        armedName?.let { cooldowns.remove(it) }
                    }

                    ext.flushNotes()
                    Thread.sleep(1000)
                } catch (e: Exception) { return@Thread }
            }
        }.start()
    }

    fun stop() {
        locConsumer?.let { try { ext.karooSystem.removeConsumer(it) } catch (e: Exception) { } }
        lapConsumer?.let { try { ext.karooSystem.removeConsumer(it) } catch (e: Exception) { } }
        segConsumer?.let { try { ext.karooSystem.removeConsumer(it) } catch (e: Exception) { } }
        navConsumer?.let { try { ext.karooSystem.removeConsumer(it) } catch (e: Exception) { } }
        rideConsumer?.let { try { ext.karooSystem.removeConsumer(it) } catch (e: Exception) { } }
        locConsumer = null; lapConsumer = null; navConsumer = null; rideConsumer = null
    }

    private fun runSim(d: Descent) {
        if (d.lengthM <= 0) return
        val kom = if (d.komSec > 0) d.komSec else d.lengthM / 11.0
        simulating = true
        active = true
        holding = false
        val len = d.lengthM
        komAvgText = if (d.komSec > 0) "%.1f".format(komAvgKmh(d)) else "--"
        myAvgText = "0.0"
        deltaText = "0"
        remainingText = fmtKm(len)
        ahead = false
        var sv = 0.0
        var init = false
        ext.beepStart()

        val speed = len / kom * 0.93
        viewSeg = d
        viewJoin = 0.0
        viewFrac = 0.0
        viewElapsed = 0.0
        var vt = 0.0
        while (vt < kom * 1.4) {
            vt += 5.0
            val along = Math.min(len, speed * vt)
            val frac = along / len
            val raw = vt - kom * expectedFrac(d.curve, frac)
            if (!init) { sv = raw; init = true } else sv += (raw - sv) * 0.15
            delta = sv
            deltaText = fmtDelta(sv)
            ahead = sv < 0
            myAvgText = "%.1f".format(along / vt * 3.6)
            needText = if (kom - vt > 1.0) "%.1f".format((len - along) / (kom - vt) * 3.6) else "--"
            remainingText = fmtKm(len - along)
            viewFrac = frac
            viewElapsed = vt
            if (frac >= 0.999) break
            try { Thread.sleep(500) } catch (e: Exception) { break }
        }

        val fin = vt - kom
        delta = fin
        deltaText = fmtDelta(fin)
        ahead = fin < 0
        remainingText = "0.00"
        active = false
        holding = true
        ext.beepEnd()
        try { Thread.sleep(15000) } catch (e: Exception) { }
        holding = false
        simulating = false
        viewSeg = null
        deltaText = "--"; komAvgText = "--"; myAvgText = "--"; remainingText = "--"
    }

    private fun idxAt(dist: Double): Int {
        if (cum.isEmpty()) return 0
        var lo = 0
        var hi = cum.size - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (cum[mid] < dist) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun resetTexts() {
        deltaText = "--"; komAvgText = "--"; myAvgText = "--"; remainingText = "--"
        needText = "--"
        ahead = false; delta = 0.0
        viewSeg = null
    }

    /** [distanza dal tracciato, frazione lungo il tracciato, lunghezza totale] o null */
    private fun onTrack(d: Descent, lat: Double, lng: Double): DoubleArray? {
        val p = ptsOf(d)
        if (p.size < 2) {
            val ds = haversine(lat, lng, d.lat, d.lng)
            return if (ds <= JOIN_OFF) doubleArrayOf(ds, 0.0, d.lengthM) else null
        }
        var total = 0.0
        val c = DoubleArray(p.size)
        for (i in 1 until p.size) {
            total += haversine(p[i - 1][0], p[i - 1][1], p[i][0], p[i][1])
            c[i] = total
        }
        if (total <= 0.0) return null
        val limit = total * JOIN_FRAC
        var bo = Double.MAX_VALUE
        var ba = 0.0
        var bi = -1
        var bt = 0.0
        var i = 0
        while (i < p.size - 1 && c[i] <= limit) {
            val r = projSeg(lat, lng, p[i][0], p[i][1], p[i + 1][0], p[i + 1][1])
            if (r[0] < bo) { bo = r[0]; ba = c[i] + (c[i + 1] - c[i]) * r[1]; bi = i; bt = r[1] }
            i++
        }
        if (bo > JOIN_OFF) return null
        // Ancora prima della linea di partenza: la proiezione cade sul punto
        // iniziale (t schiacciato a 0) ma si e' a decine di metri da li'. Il
        // 29/11/2026 su Tetti Pietra Forata l'aggancio e' scattato 44 m prima
        // della partenza: cronometro e giro partiti 4 s in anticipo.
        if (bi == 0 && bt <= 0.0 && bo > START_TOL) return null
        return doubleArrayOf(bo, ba / total, total)
    }

    /** Contachilometri della nostra media: solo in registrazione e in movimento. */
    private fun odometer(lat: Double, lng: Double) {
        val now = System.currentTimeMillis()
        if (odoMs > 0L) {
            val dt = (now - odoMs) / 1000.0
            val d = haversine(odoLat, odoLng, lat, lng)
            if (recording && ownLap && dt > 0.0 && dt <= 10.0) {
                val v = d / dt
                if (v > 1.0 && v < 35.0) { ownDist += d; ownSec += dt }
            }
        }
        odoLat = lat; odoLng = lng; odoMs = now
    }

    private fun checkApproach(list: List<Descent>, lat: Double, lng: Double, now: Long) {
        if (!haveLast) return
        for (d in list) {
            // Sui non-discesa l'avviso di avvicinamento lo da' gia' il nativo.
            if (d.lengthM <= 0.0 || (!d.isDescent && !nativeOff)) continue
            val dd = haversine(lat, lng, d.lat, d.lng)
            if (dd > APPROACH_RADIUS || dd < 50.0) continue
            if (dd >= haversine(lastLat, lastLng, d.lat, d.lng)) continue
            if (dd > haversine(lat, lng, d.endLat, d.endLng)) continue
            val last = announced[d.name] ?: 0L
            if (now - last < 300000L) continue
            announced[d.name] = now
            ext.beepApproach()
            val km = komAvgKmh(d)
            ext.notifyUser(
                "Discesa in arrivo",
                if (km > 0) "${d.name} · KOM ${"%.1f".format(km)} km/h" else d.name
            )
            return
        }
    }

    private fun onLoc(lat: Double, lng: Double) {
        odometer(lat, lng)
        if (simulating) return
        val list = descents
        if (list.isEmpty()) return
        val now = System.currentTimeMillis()
        val gapMs = if (lastLocMs > 0L) now - lastLocMs else 1000L
        lastLocMs = now

        var best = -1.0
        var bestName = ""
        for (d in list) {
            if (!d.isDescent) continue
            val dd = haversine(lat, lng, d.lat, d.lng)
            if (best < 0 || dd < best) { best = dd; bestName = d.name }
        }
        nearestDist = best
        nearestName = bestName

        val c = cur
        if (c == null) {
            checkApproach(list, lat, lng, now)

            var chosen: Descent? = null
            var chosenInfo: DoubleArray? = null

            val arm = armedName
            if (arm != null) {
                for (d in list) {
                    if (d.name != arm) continue
                    val info = onTrack(d, lat, lng)
                    if (info != null) { chosen = d; chosenInfo = info }
                    break
                }
            }

            if (chosen == null) {
                var bestFrac = Double.MAX_VALUE
                var bestOff = Double.MAX_VALUE
                for (d in list) {
                    if (d.lengthM <= 0.0) continue
                    // Gia' visto gestire dal nativo, o nativo acceso adesso: e' roba sua.
                    if (!d.isDescent && (nativeBusy(now) || nativeHandled.contains(d.name))) continue
                    val cd = cooldowns[d.name]
                    if (cd != null && now < cd) continue
                    val ds = haversine(lat, lng, d.lat, d.lng)
                    if (ds > 600.0) continue
                    if (haversine(lat, lng, d.endLat, d.endLng) < ds) continue
                    val info = onTrack(d, lat, lng) ?: continue
                    if (info[1] < bestFrac - 0.02 ||
                        (Math.abs(info[1] - bestFrac) <= 0.02 && info[0] < bestOff)) {
                        bestFrac = info[1]; bestOff = info[0]
                        chosen = d; chosenInfo = info
                    }
                }
            }

            if (chosen != null && chosenInfo != null) {
                if (chosen.name == armedName) {
                    armedName = null
                    ext.clearArmed()
                }
                begin(chosen, chosenInfo[1], chosenInfo[2], lat, lng)
            } else if (now < holdUntil) {
                holding = true
            } else if (holding) {
                holding = false
                resetTexts()
            }
            lastLat = lat; lastLng = lng; haveLast = true
            return
        }

        // Cessione al live nativo. Non sappiamo quali 200 segmenti Hammerhead
        // abbia sincronizzato, ma possiamo accorgercene: se il suo cronometro si
        // accende, ci ritiriamo in silenzio e ricordiamo quel segmento per non
        // riprovarci. Le discese non le sincronizza mai, quindi sono sempre nostre.
        if (!c.isDescent) {
            if (nativeBusy(now)) {
                nativeHandled.add(c.name)
                abortQuiet()
                return
            }
            if (provisional && now - hookMs > NATIVE_WAIT) {
                // Il nativo non si e' fatto vivo: subentriamo noi, tenendo il
                // tempo gia' contato dall'aggancio.
                provisional = false
                active = true
                viewSeg = c
                resetOwnLap()
                ext.beepStart()
            }
        }

        var off: Double
        var along: Double
        if (pts.size < 2) {
            traveled += haversine(prevLat, prevLng, lat, lng)
            along = traveled
            off = 0.0
        } else {
            val lo = Math.max(0, idxAt(alongMax - 150.0) - 1)
            val hi = Math.min(pts.size - 2, idxAt(alongMax + 200.0))
            var bo = Double.MAX_VALUE
            var ba = alongMax
            var i = lo
            while (i <= hi) {
                val r = projSeg(lat, lng, pts[i][0], pts[i][1], pts[i + 1][0], pts[i + 1][1])
                if (r[0] < bo) {
                    bo = r[0]
                    ba = cum[i] + (cum[i + 1] - cum[i]) * r[1]
                }
                i++
            }
            off = bo
            along = ba
        }
        prevLat = lat; prevLng = lng
        lastLat = lat; lastLng = lng; haveLast = true

        // L'aggancio non e' affidabile finche' non si vede avanzamento vero.
        // onTrack sceglie il punto piu' vicino in tutto il primo quarto del
        // tracciato: sui tornanti, o mentre si sta ancora salendo su una strada
        // che passa a meno di JOIN_OFF dalla discesa, quel punto puo' essere
        // centinaia di metri piu' avanti della posizione reale. Il cronometro
        // partirebbe subito mentre la progressione resta ferma, e il distacco
        // crescerebbe di un secondo al secondo senza che si stia perdendo nulla.
        // Finche' la progressione non parte, la base di partenza scorre.
        if (!confirmed) {
            // Prima si confrontava con alongMax, che avanza a ogni rilevamento:
            // sotto i 54 km/h (15 m al secondo) la conferma non arrivava mai e
            // ogni 4 s l'aggancio veniva rifatto, azzerando il cronometro. Per
            // tutto il primo quarto il distacco restava a zero e poi cresceva di
            // colpo (Sant'Antonio climb, 01/12/2026). Conta l'avanzamento dal
            // punto di aggancio.
            if (along > baseAlong + 15.0) {
                confirmed = true
            } else if (now - startMs > 4000L) {
                val info = onTrack(c, lat, lng)
                if (info == null) {
                    // Fuori dal primo quarto: l'aggancio non e' piu' rivedibile,
                    // si prosegue con la base che si ha.
                    confirmed = true
                } else {
                    startMs = now
                    joinFrac = info[1]
                    alongMax = joinFrac * polyLen
                    baseAlong = alongMax
                    traveled = alongMax
                    viewJoin = joinFrac
                    viewFrac = joinFrac
                    viewElapsed = 0.0
                    avgSmooth = -1.0
                    smoothInit = false
                    smoothVal = 0.0
                    delta = 0.0
                    deltaText = "0"
                    ahead = false
                    remainingText = fmtKm(polyLen - alongMax)
                    return
                }
            }
        }

        // Il limite di salto e' un filtro sul rumore GPS, non un tetto di velocita':
        // va commisurato al tempo passato dall'ultimo rilevamento, altrimenti dopo
        // una pausa dello stream la progressione si blocca e non riparte piu'.
        val jumpLimit = MAX_JUMP * Math.max(1.0, Math.min(gapMs / 1000.0, 10.0))
        if (along > alongMax + jumpLimit) along = alongMax
        if (along > alongMax) {
            if (along > alongMax + 2.0) lastProgressMs = now
            alongMax = along
        }

        if (off > 150.0) offTrack++ else offTrack = 0

        val stalled = now - lastProgressMs
        if (offTrack >= 15 && stalled > 20000 && now - hookMs > 20000) { abort(); return }

        val elapsed = (now - startMs) / 1000.0
        var frac = if (polyLen > 0) alongMax / polyLen else 0.0
        if (frac < 0.0) frac = 0.0
        if (frac > 1.0) frac = 1.0

        if (c.komSec > 0.0) {
            val target = c.komSec * (expectedFrac(c.curve, frac) - expectedFrac(c.curve, joinFrac))
            val raw = elapsed - target
            if (!smoothInit) { smoothVal = raw; smoothInit = true }
            else smoothVal += (raw - smoothVal) * 0.15
            delta = smoothVal
            deltaText = fmtDelta(smoothVal)
            ahead = smoothVal < 0
            komAvgText = "%.1f".format(komAvgKmh(c))
        } else {
            delta = elapsed
            deltaText = "%.0f".format(elapsed)
            ahead = false
            komAvgText = "--"
        }
        // La propria media va misurata come quella del KOM: metri UFFICIALI del
        // segmento diviso tempo. Prima si usava la media del giro del Karoo, ma
        // quella conta la distanza GPS del Karoo, che sulle strade tortuose e'
        // piu' lunga della lunghezza Strava: il 29/11/2026 su Tetti Pietra Forata
        // (3412 m) il Karoo ne aveva contati ~3540 e mostrava 35,2 km/h contro
        // il KOM a 34,2, mentre per Strava la media era 33,9 e il KOM non c'era.
        // Lisciata per non fare il dente di sega a ogni rilevamento GPS.
        if (elapsed > 3.0 && polyLen > 0.0) {
            val scale = if (c.lengthM > 0.0) c.lengthM / polyLen else 1.0
            val ridden = (alongMax - joinFrac * polyLen) * scale
            val raw = ridden / elapsed * 3.6
            avgSmooth = if (avgSmooth < 0.0) raw else avgSmooth + (raw - avgSmooth) * 0.25
            myAvgText = "%.1f".format(avgSmooth)
        } else myAvgText = "0.0"
        needText = needAvg(c, elapsed, if (polyLen > 0.0) (polyLen - alongMax) / polyLen else 0.0)
        remainingText = fmtKm(polyLen - alongMax)
        viewFrac = frac
        viewElapsed = elapsed

        val toEnd = haversine(lat, lng, c.endLat, c.endLng)
        if (toEnd < minToEnd) minToEnd = toEnd
        if (elapsed < 5.0) return
        // Traguardo passato: la distanza dall'arrivo ha smesso di calare e risale.
        val crossed = frac > 0.85 && minToEnd < 60.0 && toEnd > minToEnd + 20.0
        if (frac >= 0.985 || crossed || (frac > 0.9 && toEnd < 50.0)) finish(elapsed)
    }

    /**
     * Velocita' media che serve sul tratto che manca per chiudere nel tempo del
     * KOM: metri che mancano diviso secondi che restano. "--" se il KOM non
     * c'e' o se il tempo e' gia' finito.
     */
    private fun needAvg(c: Descent, elapsed: Double, remFrac: Double): String {
        if (c.komSec <= 0.0 || c.lengthM <= 0.0) return "--"
        val left = c.komSec * (1.0 - expectedFrac(c.curve, joinFrac)) - elapsed
        if (left <= 1.0) return "--"
        val v = c.lengthM * remFrac / left * 3.6
        return if (v > 150.0) "--" else "%.1f".format(v)
    }

    private fun begin(d: Descent, jFrac: Double, totalLen: Double, lat: Double, lng: Double) {
        cur = d
        pts = ptsOf(d)
        cum = DoubleArray(if (pts.isEmpty()) 1 else pts.size)
        polyLen = 0.0
        for (i in 1 until pts.size) {
            polyLen += haversine(pts[i - 1][0], pts[i - 1][1], pts[i][0], pts[i][1])
            cum[i] = polyLen
        }
        if (polyLen <= 0.0) polyLen = if (totalLen > 0) totalLen else d.lengthM
        joinFrac = jFrac
        alongMax = joinFrac * polyLen
        baseAlong = alongMax
        traveled = alongMax
        avgSmooth = -1.0
        viewJoin = joinFrac
        viewFrac = joinFrac
        viewElapsed = 0.0
        // I non-discesa partono provvisori: il profilo compare solo se subentriamo.
        startMs = System.currentTimeMillis()
        hookMs = startMs
        confirmed = false
        lastProgressMs = startMs
        offTrack = 0
        minToEnd = Double.MAX_VALUE
        smoothInit = false
        prevLat = lat
        prevLng = lng
        // Un segmento non in discesa potrebbe essere fra i 200 che gestisce
        // Hammerhead: si parte muti e invisibili, il tempo intanto corre.
        // Col live Strava del Karoo spento non c'e' nessuno a cui cedere: si
        // parte subito anche sulle salite. Se il nativo si accendesse lo stesso,
        // la ritirata muta resta attiva.
        provisional = !d.isDescent && !nativeOff
        viewSeg = if (!provisional) d else null
        active = !provisional
        holding = false
        delta = 0.0
        deltaText = "0"
        ahead = false
        komAvgText = if (d.komSec > 0) "%.1f".format(komAvgKmh(d)) else "--"
        myAvgText = "0.0"
        needText = needAvg(d, 0.0, 1.0 - joinFrac)
        remainingText = fmtKm(polyLen - alongMax)
        // Niente MarkLap: apriva la videata dei giri sopra il campo proprio
        // all'ingresso. La media del giro la teniamo noi da qui.
        if (!provisional) { resetOwnLap(); ext.beepStart() }
    }

    private fun finish(elapsed: Double) {
        val c = cur ?: return
        // Mai subentrati: il segmento non e' nostro, si chiude senza dire niente.
        if (provisional) { abortQuiet(); return }

        // Il tracciamento si chiude quasi sempre con qualche metro non misurato:
        // la polilinea di Strava e' semplificata, i rilevamenti arrivano a ~1 Hz e
        // la progressione e' monotona, quindi alongMax resta indietro rispetto a
        // dove si e' davvero arrivati. Scontare comunque il KOM fino in fondo
        // significava regalare il tempo di quel tratto: il risultato finale usciva
        // sistematicamente troppo generoso, anche di diversi secondi.
        // Il tratto non misurato viene invece percorso al proprio ritmo medio.
        val ridden = alongMax - joinFrac * polyLen
        var missing = polyLen - alongMax
        if (missing < 0.0) missing = 0.0
        val maxMissing = polyLen * 0.15
        if (missing > maxMissing) missing = maxMissing
        val total = if (ridden > 50.0 && elapsed > 1.0)
            elapsed + missing * (elapsed / ridden) else elapsed

        val fin = if (c.komSec > 0)
            total - c.komSec * (1.0 - expectedFrac(c.curve, joinFrac))
        else total
        delta = fin
        deltaText = if (c.komSec > 0) fmtDelta(fin) else "%.0f".format(fin)
        // Media finale sullo stesso metro del KOM: lunghezza ufficiale coperta
        // diviso tempo totale, cosi' e' coerente col distacco mostrato accanto.
        val lenOff = if (c.lengthM > 0.0) c.lengthM else polyLen
        if (total > 1.0) myAvgText = "%.1f".format(lenOff * (1.0 - joinFrac) / total * 3.6)
        viewFrac = 1.0
        viewElapsed = total
        needText = "--"
        ahead = c.komSec > 0 && fin < 0
        remainingText = "0.00"
        holdUntil = System.currentTimeMillis() + 15000L
        holding = true
        active = false
        cooldowns[c.name] = System.currentTimeMillis() + 90000L
        cur = null
        pts = emptyList()
        // Nessun lap in uscita: il giro viene segnato solo all'ingresso.
        ext.beepEnd()
    }

    private fun abort() {
        val c = cur
        if (c != null) cooldowns[c.name] = System.currentTimeMillis() + 15000L
        cur = null
        pts = emptyList()
        active = false
        holding = false
        provisional = false
        offTrack = 0
        minToEnd = Double.MAX_VALUE
        resetTexts()
    }

    /** Ritirata muta: nessun beep, nessun giro, il segmento resta al live nativo. */
    private fun abortQuiet() {
        val c = cur
        if (c != null) cooldowns[c.name] = System.currentTimeMillis() + 900000L
        cur = null
        pts = emptyList()
        active = false
        holding = false
        provisional = false
        offTrack = 0
        minToEnd = Double.MAX_VALUE
        resetTexts()
    }
}

class TemplateExtension : KarooExtension("template-id", "1.0") {

    lateinit var karooSystem: KarooSystemService
    val tracker: DescentTracker by lazy { DescentTracker(this) }
    private val overlay: MediaOverlay by lazy { MediaOverlay(applicationContext, tracker) }

    override val types by lazy {
        listOf(
            DescentDistanceType(this, extension),
            DescentDeltaType(this, extension),
            DescentProfileType(this, extension)
        )
    }

    override fun onCreate() {
        super.onCreate()
        karooSystem = KarooSystemService(applicationContext)
        tracker.reload(applicationContext)
        try { overlay.start() } catch (e: Exception) { }
        karooSystem.connect {
            tracker.start(applicationContext)
            syncAtBoot()
        }
    }

    fun setArmed(name: String) {
        try {
            applicationContext
                .getSharedPreferences("karoo_discesa", Context.MODE_PRIVATE)
                .edit().putString("armedName", name).apply()
        } catch (e: Exception) { }
    }

    fun clearArmed() {
        try {
            applicationContext
                .getSharedPreferences("karoo_discesa", Context.MODE_PRIVATE)
                .edit().remove("armedName").apply()
        } catch (e: Exception) { }
    }

    private fun syncAtBoot() {
        Thread {
            // All'avvio una notifica arriva SEMPRE, anche quando la
            // sincronizzazione viene saltata perche' gia' fatta di recente:
            // restare muti era l'unico segno di vita dell'estensione e faceva
            // sembrare che non funzionasse piu' niente.
            var attempt = 0
            while (attempt < 5) {
                attempt++
                val n = SegmentSync.sync(applicationContext, 30 * 60 * 1000L) { }
                if (n >= 0) {
                    tracker.reload(applicationContext)
                    reportState()
                    return@Thread
                }
                if (n == SegmentSync.SKIPPED) {
                    reportState()
                    return@Thread
                }
                try { Thread.sleep(180000) } catch (e: Exception) { return@Thread }
            }
            notifyUser("Discese KOM", "Sincronizzazione non riuscita: serve la rete")
        }.start()
    }

    /**
     * Stato della sincronizzazione detto nella notifica: su alcuni Karoo la
     * schermata dell'app non e' raggiungibile dalla libreria Extensions, quindi
     * i contatori devono arrivare per questa via.
     */
    private fun reportState() {
        val all = readSegments(applicationContext)
        val nDesc = all.count { it.isDescent }
        val noPoly = all.count { it.poly.isEmpty() }
        val noKom = all.count { it.komSec <= 0.0 }
        notifyUser(
            "Discese KOM",
            "${all.size} pronti, $nDesc discese, " +
                (if (noPoly > 0) "$noPoly SENZA TRACCIA" else "tutti con traccia") +
                (if (noKom > 0) ", $noKom senza KOM" else "")
        )
    }

    /** Azione "Sincronizza segmenti" richiamabile dal Karoo, senza aprire l'app. */
    override fun onBonusAction(actionId: String) {
        if (actionId != "sync-now") return
        Thread {
            notifyUser("Discese KOM", "Sincronizzazione in corso...")
            val n = SegmentSync.sync(applicationContext, 0L) { }
            when {
                n >= 0 -> { tracker.reload(applicationContext); reportState() }
                n == SegmentSync.SKIPPED ->
                    notifyUser("Discese KOM", "Sincronizzazione gia' in corso")
                else ->
                    notifyUser("Discese KOM", "Sincronizzazione non riuscita: serve la rete")
            }
        }.start()
    }

    private val pendingNotes = ArrayList<Pair<String, String>>()

    /**
     * Notifiche: mai sopra il campo mentre si e' in un segmento o nei 15 s del
     * risultato. Vengono tenute da parte e mandate appena si esce.
     */
    fun notifyUser(header: String, msg: String) {
        val t = tracker
        if (t.active || t.holding) {
            synchronized(pendingNotes) { pendingNotes.add(Pair(header, msg)) }
            return
        }
        sendNote(header, msg)
    }

    fun flushNotes() {
        val t = tracker
        if (t.active || t.holding) return
        val list = synchronized(pendingNotes) {
            val l = ArrayList(pendingNotes); pendingNotes.clear(); l
        }
        for (n in list) sendNote(n.first, n.second)
    }

    private fun sendNote(header: String, msg: String) {
        try {
            karooSystem.dispatch(
                SystemNotification(
                    id = "discese-${System.currentTimeMillis()}",
                    message = msg,
                    header = header,
                    style = SystemNotification.Style.EVENT
                )
            )
        } catch (e: Exception) { }
    }

    fun markLap() {
        // Il giro riparte da zero: la vecchia media non vale piu' e il campo
        // ripiega sul calcolo diretto finche' il Karoo non manda la nuova.
        tracker.lapAvgKmh = -1.0
        try { karooSystem.dispatch(MarkLap) } catch (e: Exception) { }
    }

    fun beepApproach() {
        try {
            karooSystem.dispatch(
                PlayBeepPattern(
                    listOf(
                        PlayBeepPattern.Tone(1200, 90),
                        PlayBeepPattern.Tone(1200, 90)
                    )
                )
            )
        } catch (e: Exception) { }
    }

    fun beepStart() {
        try {
            karooSystem.dispatch(
                PlayBeepPattern(
                    listOf(
                        PlayBeepPattern.Tone(900, 120),
                        PlayBeepPattern.Tone(1400, 220)
                    )
                )
            )
        } catch (e: Exception) { }
    }

    fun beepEnd() {
        try {
            karooSystem.dispatch(
                PlayBeepPattern(
                    listOf(
                        PlayBeepPattern.Tone(1400, 130),
                        PlayBeepPattern.Tone(1100, 130),
                        PlayBeepPattern.Tone(800, 320)
                    )
                )
            )
        } catch (e: Exception) { }
    }

    override fun startMap(emitter: Emitter<MapEffect>) {
        val segments = readSegments(applicationContext)
        val symbols = ArrayList<Symbol>()
        val lines = ArrayList<ShowPolyline>()
        // L'indice delle discese deve restare quello di readDescents(): onPoiChosen
        // ci risale per armare il segmento, quindi si conta a parte.
        var di = -1
        var si = 0
        for (s in segments) {
            val kmh = komAvgKmh(s)
            val tag = if (kmh > 0) "KOM ${"%.1f".format(kmh)} km/h · " else ""
            if (s.isDescent) {
                di++
                if (s.poly.isNotEmpty()) {
                    lines.add(ShowPolyline("discesa-$di", s.poly, 0xFFFF6600.toInt(), 8)) // discese: arancio
                }
                symbols.add(
                    Symbol.POI("disc-start-$di", s.lat, s.lng, Symbol.POI.Types.SUMMIT,
                        "${tag}INIZIO ${s.name}")
                )
                symbols.add(
                    Symbol.POI("disc-end-$di", s.endLat, s.endLng, Symbol.POI.Types.CONTROL,
                        "${tag}FINE ${s.name}")
                )
            } else {
                if (s.poly.isNotEmpty()) {
                    lines.add(ShowPolyline("segmento-$si", s.poly, 0xFF8E24AA.toInt(), 8)) // salite: viola
                }
                // Il prefisso "seg-" li tiene fuori dall armamento.
                symbols.add(
                    Symbol.POI("seg-start-$si", s.lat, s.lng, Symbol.POI.Types.GENERIC,
                        "${tag}${s.name}")
                )
                si++
            }
        }
        // Le bandierine partono subito: viaggiano tutte in un messaggio solo.
        if (symbols.isNotEmpty()) emitter.onNext(ShowSymbols(symbols))

        // Le tracce invece sono un messaggio ciascuna. Sparandone oltre duecento
        // di fila se ne perdevano quasi tutte: restavano le bandierine e nessuna
        // linea. Vengono mandate a raffica lenta, da un thread a parte, cosi' la
        // mappa fa in tempo a digerirle.
        var run = true
        Thread {
            for (l in lines) {
                if (!run) return@Thread
                try { emitter.onNext(l) } catch (e: Exception) { return@Thread }
                try { Thread.sleep(60) } catch (e: Exception) { return@Thread }
            }
        }.start()
        emitter.setCancellable { run = false }
    }

    override fun onDestroy() {
        try { tracker.stop() } catch (e: Exception) { }
        try { overlay.stop() } catch (e: Exception) { }
        try { karooSystem.disconnect() } catch (e: Exception) { }
        super.onDestroy()
    }
}

class DescentDistanceType(
    private val ext: TemplateExtension,
    extension: String
) : DataTypeImpl(extension, "descent-distance") {

    override fun startStream(emitter: Emitter<StreamState>) {
        var run = true
        Thread {
            while (run) {
                try {
                    val t = ext.tracker
                    if (t.descents.isEmpty()) {
                        t.reload(ext.applicationContext)
                        emitter.onNext(StreamState.NotAvailable)
                    } else if (t.nearestDist >= 0) {
                        emitter.onNext(
                            StreamState.Streaming(
                                DataPoint(dataTypeId, mapOf(DataType.Field.SINGLE to t.nearestDist))
                            )
                        )
                    } else {
                        emitter.onNext(StreamState.Searching)
                    }
                } catch (e: Exception) { }
                try { Thread.sleep(1000) } catch (e: Exception) { }
            }
        }.start()
        emitter.setCancellable { run = false }
    }
}

class DescentDeltaType(
    private val ext: TemplateExtension,
    extension: String
) : DataTypeImpl(extension, "descent-delta") {

    override fun startStream(emitter: Emitter<StreamState>) {
        var run = true
        Thread {
            while (run) {
                try {
                    val t = ext.tracker
                    val v = if (t.active || t.holding) t.delta
                    else if (t.lapShownKmh() >= 0) t.lapShownKmh() else 0.0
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
        var run = true
        Thread {
            while (run) {
                try {
                    val t = ext.tracker
                    val rv = RemoteViews(context.packageName, R.layout.field_delta)
                    if (t.active || t.holding) {
                        rv.setViewVisibility(R.id.field_left, View.VISIBLE)
                        rv.setTextViewText(R.id.field_kom_avg, "KOM ${t.komAvgText}")
                        rv.setTextViewText(R.id.field_my_avg, "Io ${t.myAvgText}")
                        rv.setTextViewText(R.id.field_delta_value, t.deltaText)
                        rv.setTextViewText(R.id.field_remaining, "${t.remainingText} km")
                        val color = when {
                            t.deltaText == "--" || t.komAvgText == "--" -> 0xFFFFFFFF.toInt()
                            t.ahead -> 0xFF33CC33.toInt()
                            else -> 0xFFFF4444.toInt()
                        }
                        rv.setTextColor(R.id.field_delta_value, color)
                    } else {
                        rv.setViewVisibility(R.id.field_left, View.GONE)
                        val lap = t.lapShownKmh()
                        rv.setTextViewText(
                            R.id.field_delta_value,
                            if (lap >= 0) "%.1f".format(lap) else "--"
                        )
                        rv.setTextColor(R.id.field_delta_value, 0xFFFFFFFF.toInt())
                        rv.setTextViewText(R.id.field_remaining, "km/h giro")
                    }
                    emitter.updateView(rv)
                } catch (e: Exception) { }
                try { Thread.sleep(500) } catch (e: Exception) { }
            }
        }.start()
        emitter.setCancellable { run = false }
    }
}
