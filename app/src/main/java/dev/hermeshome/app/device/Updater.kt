package dev.hermeshome.app.device

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import dev.hermeshome.app.BuildConfig
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.net.HermesClient
import dev.hermeshome.app.net.Net
import dev.hermeshome.app.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Installs a newer version of this app that the server offers. Nothing is trusted but the file itself: checksum,
 * package name, a higher version and above all the same signing certificate as the running app.
 */
object Updater {
    @Volatile var state = ""; private set
    private val running = AtomicBoolean(false)

    fun start(ctx: Context, a: JSONObject): String? {
        val path = a.optString("path")
        if (!Regex("/apk/[0-9a-f]{64}\\.apk").matches(path)) return "Ungültiger Pfad"
        val base = HermesClient.httpBase() ?: return "Keine Serveradresse"
        if (!running.compareAndSet(false, true)) return "Läuft schon"
        Hub.scope.launch(Dispatchers.IO) {
            try { run(ctx.applicationContext, base + path, a.getString("sha256"), a.getLong("size"), a.optString("version")) }
            catch (e: Throwable) { state = "Fehler: ${e.message}"; Hub.note("Update: $state") }
            finally { running.set(false) }
        }
        return null
    }

    private fun run(ctx: Context, url: String, sha: String, size: Long, version: String) {
        require(Net.allowed(url)) { "unverschlüsselt außerhalb des Heimnetzes" }
        require(size in 1..300_000_000) { "Größe" }
        state = "lädt $version"
        val f = File(ctx.cacheDir, "update.apk")
        Net.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            require(r.isSuccessful) { "HTTP ${r.code}" }
            f.outputStream().use { out ->
                val b = ByteArray(1 shl 16); var n = 0L; val s = r.body!!.byteStream()
                while (true) { val k = s.read(b); if (k < 0) break; n += k; require(n <= size) { "zu groß" }; out.write(b, 0, k) }
            }
        }
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        require(md.digest().joinToString("") { "%02x".format(it) } == sha) { "Prüfsumme falsch" }

        val pm = ctx.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val theirs = pm.getPackageArchiveInfo(f.path, flags) ?: throw IllegalStateException("keine gültige APK")
        val mine = pm.getPackageInfo(ctx.packageName, flags)
        require(theirs.packageName == ctx.packageName) { "fremdes Paket" }
        require(theirs.longVersionCode > mine.longVersionCode) { "nicht neuer (${theirs.versionName})" }
        fun certs(i: android.content.pm.PackageInfo) = i.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()
        require(certs(theirs).isNotEmpty() && certs(theirs) == certs(mine)) { "andere Signatur" }

        state = "installiert ${theirs.versionName}"
        Hub.note("Update: ${BuildConfig.VERSION_NAME} → ${theirs.versionName}")
        if (Prefs.rootOk && byRoot(ctx, f)) return
        bySession(ctx, f)
    }

    /** The app is replaced while this runs, so the shell has to outlive it. */
    private fun byRoot(ctx: Context, f: File): Boolean {
        val script = "cp '${f.path}' /data/local/tmp/hermeshome.apk && chmod 644 /data/local/tmp/hermeshome.apk && " +
            "(setsid sh -c 'sleep 1; pm install -r /data/local/tmp/hermeshome.apk; rm -f /data/local/tmp/hermeshome.apk; am start -n ${ctx.packageName}/${MainActivity::class.java.name}' >/dev/null 2>&1 &)"
        return Root.sh(script, 20) != null
    }

    private fun bySession(ctx: Context, f: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName); setSize(f.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("app", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            s.commit(PendingIntent.getBroadcast(ctx, 77, Intent(ctx, Result::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE).intentSender)
        }
    }

    /** Result of a session install; Android may want one tap from the user. */
    class Result : BroadcastReceiver() {
        override fun onReceive(ctx: Context, i: Intent) {
            when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    state = "wartet auf Bestätigung am Gerät"; Hub.note("Update: $state"); Hub.poke()
                    @Suppress("DEPRECATION") (i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let { runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                }
                PackageInstaller.STATUS_SUCCESS -> state = "fertig"
                else -> { state = "Fehler $s: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}"; Hub.note("Update: $state") }
            }
        }
    }
}
