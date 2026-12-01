package dev.hermeshome.bench

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Process
import org.json.JSONObject
import kotlin.concurrent.thread

/** Runs exactly one job in the ":job" process, writes the result and ends the process. */
class JobHost : Service() {
    override fun onBind(intent: Intent): IBinder {
        val job = intent.getStringExtra("job")!!
        val env = Env(this)
        // BIND_AUTO_CREATE restarts a dead service; the marker keeps a crashed job from running twice.
        if (env.started(job).createNewFile()) thread {
            try {
                env.append(job, "ok", Jobs.run(env, job))
            } catch (e: Jobs.Missing) {
                env.append(job, "missing", JSONObject().put("error", e.message))
            } catch (e: Throwable) {
                env.append(job, "error", JSONObject().put("error", "$e").put("at", e.stackTrace.take(6).joinToString()))
            }
            Process.killProcess(Process.myPid())
        } else thread { Process.killProcess(Process.myPid()) }
        return Binder()
    }
}

/** Runs a queue of jobs one after another. All callbacks arrive on the main thread. */
class Queue(private val ctx: Context, private val env: Env, jobs: List<String>, private val log: (String) -> Unit, private val done: () -> Unit) {
    private val rest = ArrayDeque(jobs)

    fun next() {
        val job = rest.removeFirstOrNull() ?: return done()
        log("▶ $job")
        env.started(job).delete()
        val before = env.allResults().size
        val conn = object : ServiceConnection {
            private var finished = false
            override fun onServiceConnected(n: ComponentName, b: IBinder) {}
            override fun onServiceDisconnected(n: ComponentName) = finish()
            override fun onBindingDied(n: ComponentName) = finish()
            private fun finish() {
                if (finished) return
                finished = true
                ctx.unbindService(this)
                if (env.allResults().size == before) env.append(job, "crash", JSONObject().put("error", "Prozess beendet (Absturz oder zu wenig RAM)"))
                env.allResults().lastOrNull { it.getString("job") == job }?.let { log(summary(it)) }
                android.os.Handler(ctx.mainLooper).postDelayed({ next() }, 1500)
            }
        }
        // The data URI makes each bind a distinct intent, otherwise onBind is not called again.
        val i = Intent(ctx, JobHost::class.java).putExtra("job", job).setData(android.net.Uri.parse("job:$job"))
        ctx.bindService(i, conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
    }

    private fun summary(r: JSONObject): String {
        val d = r.getJSONObject("data")
        val keys = d.keys().asSequence().filter { d.get(it) is Number || d.get(it) is Boolean || it == "error" || it == "model" }
        return "  ${r.getString("status")}: " + keys.joinToString { "$it=${d.get(it)}" }
    }
}
