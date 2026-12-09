// Actualizaciones desde GitHub Releases (docs/mobile.md): cada versión (tag vX.Y.Z) trae el APK
// firmado y latest-android.json ({version, url, sha256}), que arma .github/scripts/android-release.sh.
// Basado en el de Haze.
//
// La firma la controla Android: un APK firmado con otra clave no se instala encima (por eso las
// builds de debug no se actualizan). Acá se verifica que lo bajado sea lo publicado (sha256).
package dev.mrtn.library

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object Updater {
    private const val PREFS = "library"
    private const val CHECKED = "update_checked"
    /** Cada cuánto se busca una versión nueva (al abrir la app o volver a ella). */
    private const val EVERY_MS = 6 * 60 * 60 * 1000L
    /** Un APK más grande que esto no es el nuestro (el de verdad pesa unos MB). */
    private const val MAX_BYTES = 100L * 1024 * 1024

    /** Las builds de release buscan actualizaciones; las de debug no (otra firma). */
    val enabled get() = !BuildConfig.DEBUG && BuildConfig.UPDATES.isNotEmpty()

    /** El APK bajado y verificado, listo para instalar, y su versión. */
    @Volatile var ready: File? = null
        private set
    @Volatile var readyVersion: String? = null
        private set

    fun due(ctx: Context): Boolean {
        val last = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(CHECKED, 0)
        return System.currentTimeMillis() - last > EVERY_MS
    }

    /** Busca y baja la versión nueva si hay una. Bloquea: llamar fuera del hilo de la UI.
     *  Devuelve la versión lista para instalar, o null. `onDownload` avisa la versión cuando empieza
     *  a bajarla y `onProgress` cómo va (0 a 1, de a 2 %), desde este mismo hilo. */
    fun check(ctx: Context, onDownload: (String) -> Unit = {}, onProgress: (Float) -> Unit = {}): String? {
        val update = File(ctx.cacheDir, "update.apk")
        val latest = latest() ?: return null
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(CHECKED, System.currentTimeMillis()).apply()
        val version = latest.optString("version")
        if (!newer(version, BuildConfig.VERSION_NAME)) {
            update.delete()
            return null
        }
        if (readyVersion == version && ready?.exists() == true) return version
        onDownload(version)
        download(ctx, latest.getString("url"), latest.getString("sha256"), update, onProgress)
        readyVersion = version
        return version
    }

    /** a > b, comparando MAYOR.MENOR.PARCHE como números. */
    fun newer(a: String, b: String): Boolean {
        val pa = a.split(".").map { it.toIntOrNull() ?: return false }
        val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** El último Release, o null si no hay (todavía ninguno, o salió sin APK). */
    private fun latest(): JSONObject? {
        val c = URL(BuildConfig.UPDATES).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "LibraryApp/${BuildConfig.VERSION_NAME}")
        try {
            return when (c.responseCode) {
                200 -> JSONObject(c.inputStream.bufferedReader().use { it.readText().take(16_384) })
                404 -> null
                else -> throw IllegalStateException("GitHub returned ${c.responseCode}")
            }
        } finally {
            c.disconnect()
        }
    }

    /** Baja el APK a `dest` si el sha256 coincide con el publicado. */
    private fun download(ctx: Context, url: String, sha256: String, dest: File, onProgress: (Float) -> Unit) {
        val part = File(ctx.cacheDir, "update.apk.part")
        ready = null
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "LibraryApp/${BuildConfig.VERSION_NAME}")
        try {
            if (c.responseCode != 200) throw IllegalStateException("GitHub returned ${c.responseCode}")
            val size = c.contentLengthLong
            if (size > MAX_BYTES) throw IllegalStateException("APK too big")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var last = 0f
            c.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) throw IllegalStateException("APK too big")
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        if (size > 0) {
                            val p = total.toFloat() / size
                            if (p - last >= 0.02f) {
                                last = p
                                onProgress(p)
                            }
                        }
                    }
                }
            }
            val hex = digest.digest().joinToString("") { "%02x".format(it) }
            if (!hex.equals(sha256.trim(), ignoreCase = true)) throw IllegalStateException("The downloaded APK doesn't match the published one")
            dest.delete()
            if (!part.renameTo(dest)) throw IllegalStateException("Couldn't save the APK")
            ready = dest
        } finally {
            part.delete()
            c.disconnect()
        }
    }

    /** Si Android deja que la app instale APKs ("Instalar apps desconocidas"). */
    fun allowed(ctx: Context): Boolean = ctx.packageManager.canRequestPackageInstalls()

    /** Abre el ajuste del sistema para dar ese permiso. */
    fun openPermission(activity: Activity) {
        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
    }

    /** Se puede instalar sin preguntar: Android 12 o más nuevo, con el permiso, y fue esta app la que
     *  instaló la versión actual (la primera vez, que se instala a mano, no). */
    fun silent(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31 || !allowed(ctx)) return false
        return try {
            ctx.packageManager.getInstallSourceInfo(ctx.packageName).installingPackageName == ctx.packageName
        } catch (_: Exception) {
            false
        }
    }

    /** Instala `ready`. Android cierra la app para reemplazarla; si hace falta confirmar, el
     *  sistema muestra su diálogo (InstallResult). Bloquea un momento: copia el APK. */
    fun install(ctx: Context) {
        val apk = ready ?: return
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("app.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(ctx, InstallResult::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(ctx, id, intent, flags).intentSender)
        }
    }
}

/** Lo que responde el instalador. Si pide confirmación, se muestra el diálogo del sistema. */
class InstallResult : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    ctx.startActivity(confirm)
                } catch (e: Exception) {
                    // Desde segundo plano Android no deja abrir el diálogo: se ofrece de nuevo al volver.
                    Log.w("library", "no se pudo pedir confirmación para actualizar: ${e.message}")
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Log.w("library", "la actualización falló: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }
}
