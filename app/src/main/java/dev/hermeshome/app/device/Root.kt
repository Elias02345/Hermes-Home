package dev.hermeshome.app.device

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Prefs
import java.util.concurrent.TimeUnit

/** Fixed, small set of root commands. Text from the agent is never passed to a shell. */
object Root {
    fun sh(cmd: String, timeoutS: Long = 10): String? = runCatching {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = kotlin.concurrent.thread { runCatching { p.inputStream.bufferedReader().forEachLine { out.append(it).append('\n') } } }
        if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) { p.destroyForcibly(); return null }
        reader.join(500)
        out.toString().trim().takeIf { p.exitValue() == 0 }
    }.getOrNull()

    /** May show the Magisk dialog, so give the user time to answer. */
    fun ask(): Boolean = (sh("id -u", 30) == "0").also { Prefs.rootOk = it }

    /** Why [ask] failed, in words for the settings page. */
    fun denial(): String = if (runCatching { ProcessBuilder("su", "-v").redirectErrorStream(true).start().waitFor() }.isFailure) "Kein su gefunden."
        else "Magisk hat abgelehnt. Öffne Magisk, Reiter Superuser, und schalte Hermes Home ein. Taucht es dort nicht auf: Magisk, Einstellungen, Superuser-Zugriff auf „Apps und ADB“ stellen."

    private const val SERVICES = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES

    /** Works without root if WRITE_SECURE_SETTINGS was granted over adb. Some ROMs crash on the settings page itself. */
    fun enableControl(ctx: Context): Boolean {
        if (ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return false
        return runCatching {
            val me = "${ctx.packageName}/dev.hermeshome.app.device.ControlService"
            val all = Settings.Secure.getString(ctx.contentResolver, SERVICES).orEmpty().split(':').filter { it.isNotEmpty() && it != "null" }
            if (me !in all) Settings.Secure.putString(ctx.contentResolver, SERVICES, (all + me).joinToString(":"))
            Settings.Secure.putInt(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            Prefs.controlWanted = true
        }.onFailure { Hub.note("Gerätesteuerung: $it") }.isSuccess
    }

    /** Only restores what the user switched on before. */
    fun keepControl(ctx: Context) { if (Prefs.controlWanted) enableControl(ctx) }

    /** Grants everything the app needs in one go. Returns the steps that failed. */
    fun provision(ctx: Context, asHome: Boolean): List<String> {
        val pkg = ctx.packageName
        val acc = "$pkg/dev.hermeshome.app.device.ControlService"
        val lis = "$pkg/dev.hermeshome.app.device.NotificationHub"
        val failed = ArrayList<String>()
        fun step(name: String, cmd: String) { if (sh(cmd) == null) { failed += name; Hub.note("Root-Schritt fehlgeschlagen: $name") } }
        for (perm in listOf("RECORD_AUDIO", "POST_NOTIFICATIONS", "BLUETOOTH_CONNECT", "WRITE_SECURE_SETTINGS")) step(perm, "pm grant $pkg android.permission.$perm || true")
        for (op in listOf("SYSTEM_ALERT_WINDOW", "WRITE_SETTINGS", "REQUEST_INSTALL_PACKAGES", "TURN_SCREEN_ON", "SCHEDULE_EXACT_ALARM")) step(op, "appops set $pkg $op allow || true")
        step("Akku-Optimierung", "dumpsys deviceidle whitelist +$pkg")
        step("Benachrichtigungen", "cmd notification allow_listener $lis")
        step("Nicht stören", "cmd notification allow_dnd $pkg || true")
        step("Steuerung", "cur=\$(settings get secure enabled_accessibility_services); case \"\$cur\" in *$acc*) ;; null|'') settings put secure enabled_accessibility_services $acc;; *) settings put secure enabled_accessibility_services \"\$cur:$acc\";; esac; settings put secure accessibility_enabled 1")
        Prefs.controlWanted = true
        val now = sh("settings get secure enabled_accessibility_services").orEmpty()
        if (acc !in now) { failed += "Gerätesteuerung"; Hub.note("Gerätesteuerung nicht übernommen, System meldet: ${now.ifEmpty { "nichts" }}") }
        step("Display an am Netzteil", "settings put global stay_on_while_plugged_in 7")
        if (asHome) step("Startbildschirm", "cmd package set-home-activity $pkg/dev.hermeshome.app.ui.MainActivity")
        Hub.note("Root-Einrichtung fertig, ${failed.size} Schritte fehlgeschlagen")
        return failed
    }
}
