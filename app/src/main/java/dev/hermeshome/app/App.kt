package dev.hermeshome.app

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Process
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Lang
import dev.hermeshome.app.core.Prefs
import dev.hermeshome.app.ui.MainActivity
import dev.hermeshome.app.voice.Models
import dev.hermeshome.app.voice.People
import java.io.File
import kotlin.system.exitProcess

class App : Application() {
    lateinit var models: Models; private set
    lateinit var people: People; private set

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Lang.load(this)
        dev.hermeshome.app.device.Caps.app = this
        models = Models(this)
        people = People(this)
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // A wall device has nobody to tap "restart": log, come back on our own, but never in a fast loop.
            runCatching { File(filesDir, "crash.txt").writeText("${java.util.Date()}\n${t.name}\n${e.stackTraceToString()}") }
            android.util.Log.e("HermesHome", "crash", e)
            val last = getSharedPreferences("crash", MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val fast = now - last.getLong("t", 0) < 30_000
            last.edit().putLong("t", now).commit()
            if (Prefs.setupDone && !fast) getSystemService(AlarmManager::class.java).set(AlarmManager.RTC_WAKEUP, now + 1500,
                PendingIntent.getActivity(this, 9, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT))
            Process.killProcess(Process.myPid()); exitProcess(10)
        }
        Hub.note("Hermes Home ${BuildConfig.VERSION_NAME} gestartet")
        File(filesDir, "crash.txt").takeIf { it.exists() }?.let { Hub.note("Letzter Absturz: " + it.readText().lines().take(3).joinToString(" ")) }
    }
}
