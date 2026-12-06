// Las direcciones del server: normalizarlas, comprobar que son nuestro server (GET /api/health),
// guardarlas y elegir cuál usar. Puede haber varias del mismo server (Tailscale, la red de casa,
// https y http): la primera de la lista es la preferida. Nada de la tailnet viaja en el APK (el
// repo es público): se escriben al abrir la app la primera vez.
package dev.mrtn.library

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object Server {
    private const val PREFS = "library"
    private const val KEY = "servers"
    /** La clave de cuando había una sola dirección (se migra sola). */
    private const val OLD_KEY = "server"

    /** Las direcciones guardadas, la preferida primero. */
    fun list(ctx: Context): List<String> {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.getString(KEY, null)?.let { raw ->
            return try {
                val a = JSONArray(raw)
                List(a.length()) { a.getString(it) }
            } catch (_: Exception) {
                emptyList()
            }
        }
        return listOfNotNull(p.getString(OLD_KEY, null))
    }

    fun save(ctx: Context, list: List<String>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, JSONArray(list.distinct()).toString())
            .remove(OLD_KEY)
            .apply()
    }

    /** Solo el origen (`esquema://host[:puerto]`), sin ruta ni barra final. */
    fun origin(url: String): String? {
        val u = Uri.parse(url)
        val scheme = u.scheme?.lowercase() ?: return null
        val host = u.host?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        return if (u.port == -1) "$scheme://$host" else "$scheme://$host:${u.port}"
    }

    /** Las direcciones a probar para lo que escribió la persona: sin esquema, https y después http. */
    fun candidates(input: String): List<String> {
        val s = input.trim().trimEnd('/')
        if (s.isEmpty()) return emptyList()
        val list = if (s.contains("://")) listOf(s) else listOf("https://$s", "http://$s")
        return list.mapNotNull { origin(it) }.distinct()
    }

    /** Lo que escribió la persona, ya comprobado (https si anda, si no http), o null. */
    fun find(input: String): String? = pick(candidates(input))

    /** La primera de la lista (en ese orden) que responde como nuestro server, o null. Se prueban
     *  todas a la vez: si la preferida contesta enseguida no se espera a las demás, y una que no
     *  contesta no demora más que su timeout. Bloquea: llamar fuera del hilo de la UI. */
    fun pick(list: List<String>): String? {
        if (list.isEmpty()) return null
        val pool = Executors.newFixedThreadPool(list.size)
        try {
            val futures = list.map { o -> pool.submit<Boolean> { isOurs(o) } }
            return list.indices.firstOrNull { i ->
                try { futures[i].get(15, TimeUnit.SECONDS) } catch (_: Exception) { false }
            }?.let { list[it] }
        } finally {
            pool.shutdownNow()
        }
    }

    /** Responde como nuestro server. Bloquea. */
    fun isOurs(origin: String): Boolean = try {
        val c = URL("$origin/api/health").openConnection() as HttpURLConnection
        c.connectTimeout = 4000
        c.readTimeout = 6000
        c.instanceFollowRedirects = false
        try {
            if (c.responseCode != 200) false
            else {
                val body = c.inputStream.bufferedReader().use { it.readText().take(4096) }
                val j = JSONObject(body)
                j.optBoolean("ok") && j.has("name") && j.has("version")
            }
        } finally {
            c.disconnect()
        }
    } catch (_: Exception) {
        false
    }
}
