package io.hammerhead.karooexttemplate.extension

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object SegmentSync {

    // ====== LE TUE CHIAVI STRAVA ======
    private const val CLIENT_ID = "190895"
    private const val CLIENT_SECRET = "827974f8301df4438afac3c05be00a4dfd723817"
    private const val REFRESH_TOKEN = "31475ab564010a7acb01268571b6251b2ea05f78"
    // ==================================

    const val SKIPPED = -2
    const val FAILED = -1

    /** Errore HTTP con il codice, per distinguere il limite di richieste dal resto. */
    class HttpError(val code: Int) : RuntimeException("HTTP " + code)

    /** 429 e' il limite di richieste Strava: inutile insistere, si riprende dopo. */
    private fun isRateLimit(e: Exception) = e is HttpError && e.code == 429

    /** 4xx diverso da 429: quel segmento non e' leggibile, ma gli altri si'. */
    private fun isSegmentFault(e: Exception) = e is HttpError && e.code in 400..499

    @Volatile private var running = false

    fun lastSyncMs(context: Context): Long =
        context.getSharedPreferences("karoo_discesa", Context.MODE_PRIVATE)
            .getLong("lastSync", 0L)

    /**
     * Salva SEMPRE tutti i segmenti preferiti; KOM e profilo vengono
     * aggiunti man mano, senza mai ridurre la lista. Il profilo altimetrico
     * viene scaricato solo per le discese, che sono le uniche tracciate.
     *
     * @return il numero di segmenti salvati, oppure FAILED / SKIPPED.
     */
    fun sync(context: Context, minIntervalMs: Long, progress: (String) -> Unit): Int {
        if (running) return SKIPPED
        val prefs = context.getSharedPreferences("karoo_discesa", Context.MODE_PRIVATE)
        val last = prefs.getLong("lastSync", 0L)
        if (minIntervalMs > 0 && last > 0 && System.currentTimeMillis() - last < minIntervalMs) {
            return SKIPPED
        }
        running = true
        try {
            val token = getAccessToken()

            val cache = try {
                JSONObject(prefs.getString("segcache", "{}") ?: "{}")
            } catch (e: Exception) { JSONObject() }

            // quel che già avevamo salvato, per non perdere nulla
            val prev = HashMap<String, JSONObject>()
            try {
                val a = JSONArray(prefs.getString("descents", "[]") ?: "[]")
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    val k = o.optString("id", "")
                    if (k.isNotEmpty()) prev[k] = o
                }
            } catch (e: Exception) { }

            progress("Scarico l'elenco dei preferiti...")

            val starred = ArrayList<JSONObject>()
            var page = 1
            while (true) {
                val arr = JSONArray(apiGet("/segments/starred?per_page=200&page=$page", token))
                if (arr.length() == 0) break
                for (i in 0 until arr.length()) starred.add(arr.getJSONObject(i))
                progress("Preferiti trovati: ${starred.size}...")
                if (arr.length() < 200) break
                page++
                Thread.sleep(200)
            }

            // Tutti i preferiti finiscono in elenco: le discese per essere tracciate,
            // gli altri per comparire sulla mappa con la media del KOM davanti al nome.
            val segments = ArrayList<JSONObject>()
            for (s in starred) {
                if (s.optJSONArray("start_latlng") != null) segments.add(s)
            }
            var nDescents = 0
            for (s in segments) if (s.optDouble("average_grade", 0.0) < 0) nDescents++

            progress("Preferiti: ${starred.size} · in discesa: $nDescents")

            val result = JSONArray()
            var errors = 0
            var fetched = 0
            var missing = 0
            var budget = true

            for (seg in segments) {
                val id = seg.getLong("id")
                val key = id.toString()
                val isDescent = seg.optDouble("average_grade", 0.0) < 0

                var kom = ""
                var poly = ""
                var curve = ""
                var elev = ""

                // 1) dalla cache
                val c = if (cache.has(key)) cache.getJSONObject(key) else null
                if (c != null) {
                    kom = c.optString("kom", "")
                    poly = c.optString("poly", "")
                    curve = c.optString("curve", "")
                    elev = c.optString("elev", "")
                }
                // 2) da quel che avevamo già salvato
                val pv = prev[key]
                if (pv != null) {
                    // "n/d" e' il segnaposto scritto nella lista salvata: se rientrasse
                    // qui verrebbe scambiato per un KOM valido e non si riproverebbe mai.
                    if (kom.isBlank()) {
                        val k = pv.optString("kom", "")
                        if (k != "n/d") kom = k
                    }
                    if (poly.isBlank()) poly = pv.optString("poly", "")
                    if (curve.isBlank()) curve = pv.optString("curve", "")
                    if (elev.isBlank()) elev = pv.optString("elev", "")
                }

                // 3) scarico solo quel che manca, e solo se c'è budget
                if (budget && (kom.isBlank() || poly.isBlank())) {
                    try {
                        val detail = JSONObject(apiGet("/segments/$id", token))
                        val k = detail.optJSONObject("xoms")?.optString("kom") ?: ""
                        if (k.isNotBlank()) kom = k
                        // Su parecchi segmenti Strava lascia vuoto "polyline" e
                        // popola solo "summary_polyline". Prendendo solo il primo
                        // si salvava la traccia vuota per sempre: sulla mappa
                        // comparivano le bandierine ma non la linea.
                        val m = detail.optJSONObject("map")
                        var p = m?.optString("polyline") ?: ""
                        if (p.isBlank()) p = m?.optString("summary_polyline") ?: ""
                        if (p.isNotBlank()) poly = p
                        fetched++
                        Thread.sleep(250)
                    } catch (e: Exception) {
                        // Prima bastavano tre errori qualsiasi per spegnere budget e
                        // saltare TUTTI i segmenti successivi: tre segmenti guasti
                        // lasciavano senza traccia tutta la coda della lista, a ogni
                        // sincronizzazione. Ora solo il limite di richieste ferma.
                        if (isRateLimit(e)) budget = false
                        else if (!isSegmentFault(e)) {
                            errors++
                            if (errors >= 8) budget = false
                        }
                    }
                }

                // Il profilo altimetrico disegnato nel campo "Profilo discesa" arriva
                // dalla stessa chiamata della curva: per le discese gia' in cache
                // senza profilo si rifa' quella chiamata una volta sola.
                if (budget && poly.isNotBlank() &&
                    (curve.isBlank() || elev.isBlank())) {
                    try {
                        val st = JSONObject(
                            apiGet("/segments/$id/streams?keys=distance,altitude&key_by_type=true", token)
                        )
                        val dd = st.optJSONObject("distance")?.optJSONArray("data")
                        val aa = st.optJSONObject("altitude")?.optJSONArray("data")
                        val nc = buildCurve(dd, aa)
                        if (nc.isNotBlank()) curve = nc
                        // Profilo per tutti: col live Strava del Karoo spento anche le
                        // salite usano il nostro campo.
                        // Profilo per tutti: le salite che il Karoo non sincronizza
                        // (oltre i suoi 200) le prendiamo noi, col nostro campo.
                        val ne = buildElev(dd, aa)
                        if (ne.isNotBlank()) elev = ne
                        fetched++
                        Thread.sleep(250)
                    } catch (e: Exception) {
                        if (isRateLimit(e)) budget = false
                        else if (!isSegmentFault(e)) {
                            errors++
                            if (errors >= 8) budget = false
                        }
                    }
                }

                // aggiorno la cache con quel che ho
                if (kom.isNotBlank() || poly.isNotBlank() || curve.isNotBlank()) {
                    val nc = JSONObject()
                    nc.put("kom", kom)
                    nc.put("poly", poly)
                    nc.put("curve", curve)
                    nc.put("elev", elev)
                    cache.put(key, nc)
                }
                if (kom.isBlank() || poly.isBlank() || curve.isBlank() || elev.isBlank()) missing++

                // il segmento entra SEMPRE nella lista
                val start = seg.getJSONArray("start_latlng")
                val end = seg.optJSONArray("end_latlng")
                val sLat = start.getDouble(0)
                val sLng = start.getDouble(1)
                val eLat = if (end != null && end.length() >= 2) end.getDouble(0) else sLat
                val eLng = if (end != null && end.length() >= 2) end.getDouble(1) else sLng

                val o = JSONObject()
                o.put("id", key)
                o.put("name", seg.optString("name", "(senza nome)"))
                o.put("lat", sLat); o.put("lng", sLng)
                o.put("endLat", eLat); o.put("endLng", eLng)
                o.put("poly", poly)
                o.put("kom", if (kom.isBlank()) "n/d" else kom)
                o.put("len", seg.optDouble("distance", 0.0).toInt())
                o.put("curve", curve)
                o.put("elev", elev)
                o.put("desc", isDescent)
                result.put(o)

                if (result.length() % 5 == 0) {
                    progress("Segmenti: ${result.length()} / ${segments.size}" +
                            if (!budget) "\n(limite Strava: completo più tardi)" else "")
                }
            }

            val ed = prefs.edit()
            ed.putString("segcache", cache.toString())
            ed.putString("descents", result.toString())
            // considero completa la sincronizzazione solo se non manca nulla
            if (budget && missing == 0) ed.putLong("lastSync", System.currentTimeMillis())
            else ed.putLong("lastSync", 0L)
            ed.apply()

            if (!budget) {
                progress("Limite Strava raggiunto.\n${result.length()} segmenti salvati, " +
                        "$missing da completare: riapri tra ~15 minuti")
            }
            return result.length()
        } catch (e: Exception) {
            progress("Errore: ${e.message}")
            return FAILED
        } finally {
            running = false
        }
    }

    /**
     * Profilo altimetrico ricampionato a passo costante (100 tratti), quote in
     * metri con un decimale. Serve solo a disegnare: la lunghezza vera e' "len".
     */
    private fun buildElev(distances: JSONArray?, altitudes: JSONArray?): String {
        if (distances == null || altitudes == null) return ""
        val n = Math.min(distances.length(), altitudes.length())
        if (n < 5) return ""
        val d = DoubleArray(n) { distances.optDouble(it, 0.0) }
        val a = DoubleArray(n) { altitudes.optDouble(it, 0.0) }
        val tot = d[n - 1] - d[0]
        if (tot <= 0.0) return ""
        val steps = 100
        val sb = StringBuilder()
        var idx = 1
        for (k in 0..steps) {
            val target = d[0] + tot * k / steps
            while (idx < n - 1 && d[idx] < target) idx++
            val d0 = d[idx - 1]; val d1 = d[idx]
            val v = if (d1 > d0) a[idx - 1] + (a[idx] - a[idx - 1]) * (target - d0) / (d1 - d0)
            else a[idx]
            if (k > 0) sb.append(",")
            sb.append(String.format(java.util.Locale.US, "%.1f", v))
        }
        return sb.toString()
    }

    private fun buildCurve(distances: JSONArray?, altitudes: JSONArray?): String {
        if (distances == null || altitudes == null) return ""
        val n = Math.min(distances.length(), altitudes.length())
        if (n < 5) return ""

        val d = DoubleArray(n)
        val a = DoubleArray(n)
        for (i in 0 until n) {
            d[i] = distances.optDouble(i, 0.0)
            a[i] = altitudes.optDouble(i, 0.0)
        }

        val sm = DoubleArray(n)
        for (i in 0 until n) {
            var s = 0.0
            var c = 0
            var j = Math.max(0, i - 2)
            val jmax = Math.min(n - 1, i + 2)
            while (j <= jmax) { s += a[j]; c++; j++ }
            sm[i] = s / c
        }

        val cumD = DoubleArray(n)
        val cumT = DoubleArray(n)
        for (i in 1 until n) {
            val dd = d[i] - d[i - 1]
            if (dd <= 0.0) { cumD[i] = cumD[i - 1]; cumT[i] = cumT[i - 1]; continue }
            val g = (sm[i] - sm[i - 1]) / dd
            var v = if (g < 0.0) Math.sqrt(900.0 + 20000.0 * (-g))
            else Math.sqrt(900.0 / (1.0 + 15.0 * g))
            if (v < 8.0) v = 8.0
            if (v > 75.0) v = 75.0
            cumD[i] = cumD[i - 1] + dd
            cumT[i] = cumT[i - 1] + dd / (v / 3.6)
        }

        val totD = cumD[n - 1]
        val totT = cumT[n - 1]
        if (totD <= 0.0 || totT <= 0.0) return ""

        val steps = 50
        val sb = StringBuilder()
        var idx = 1
        for (k in 0..steps) {
            val target = totD * k / steps
            while (idx < n - 1 && cumD[idx] < target) idx++
            val d0 = cumD[idx - 1]; val d1 = cumD[idx]
            val t0 = cumT[idx - 1]; val t1 = cumT[idx]
            val t = if (d1 > d0) t0 + (t1 - t0) * (target - d0) / (d1 - d0) else t0
            if (k > 0) sb.append(",")
            sb.append(String.format(java.util.Locale.US, "%.4f", t / totT))
        }
        return sb.toString()
    }

    private fun getAccessToken(): String {
        val conn = (URL("https://www.strava.com/oauth/token").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        val body = "client_id=$CLIENT_ID&client_secret=$CLIENT_SECRET&refresh_token=$REFRESH_TOKEN&grant_type=refresh_token"
        conn.outputStream.use { it.write(body.toByteArray()) }
        return JSONObject(readResponse(conn)).getString("access_token")
    }

    private fun apiGet(endpoint: String, token: String): String {
        val conn = (URL("https://www.strava.com/api/v3$endpoint").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("Authorization", "Bearer $token")
        }
        return readResponse(conn)
    }

    private fun readResponse(conn: HttpURLConnection): String {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw HttpError(code)
        return text
    }
}
