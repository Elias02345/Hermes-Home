package dev.hermeshome.bench

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object Root {
    fun sh(cmd: String, timeoutS: Long = 8): String? = runCatching {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = kotlin.concurrent.thread { p.inputStream.bufferedReader().forEachLine { out.append(it).append('\n') } }
        if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) { p.destroyForcibly(); return null }
        reader.join(500)
        out.toString().trim().takeIf { p.exitValue() == 0 }
    }.getOrNull()

    fun available(): Boolean = sh("id -u") == "0"

    /** Known charge switches: node, value that stops charging, value that resumes it. */
    private val SWITCHES = listOf(
        Triple("/sys/class/power_supply/battery/batt_slate_mode", "1", "0"),
        Triple("/sys/class/power_supply/battery/charging_enabled", "0", "1"),
        Triple("/sys/class/power_supply/battery/input_suspend", "1", "0"),
        Triple("/sys/class/power_supply/battery/charge_disable", "1", "0"),
    )

    /** Samsung limits that take a percentage or a mode; only listed here, never written. */
    private val LISTED = listOf("store_mode", "batt_full_capacity", "siop_level", "charge_control_limit", "charge_control_end_threshold")

    fun listSwitches(): JSONObject = JSONObject().apply {
        SWITCHES.forEach { (n, _, _) -> put(n.substringAfterLast('/'), sh("cat $n") ?: JSONObject.NULL) }
        LISTED.forEach { put(it, sh("cat /sys/class/power_supply/battery/$it") ?: JSONObject.NULL) }
        put("status", sh("cat /sys/class/power_supply/battery/status") ?: JSONObject.NULL)
        put("current_now", sh("cat /sys/class/power_supply/battery/current_now") ?: JSONObject.NULL)
    }

    /** Stops charging for a few seconds per switch, records the effect, then always restores the old value. */
    fun tryChargeSwitches(log: (String) -> Unit): JSONArray {
        val res = JSONArray()
        for ((node, off, on) in SWITCHES) {
            val old = sh("cat $node") ?: continue
            fun state() = "${sh("cat /sys/class/power_supply/battery/status")} / ${sh("cat /sys/class/power_supply/battery/current_now")}"
            val before = state()
            var during = "?"
            try {
                sh("echo $off > $node"); Thread.sleep(6000); during = state()
            } finally {
                if (sh("echo ${old.ifEmpty { on }} > $node") == null) sh("echo $on > $node")
            }
            Thread.sleep(3000)
            val row = JSONObject().put("node", node).put("before", before).put("during", during).put("after", state()).put("restored", sh("cat $node") == old)
            log("${node.substringAfterLast('/')}: $before → $during → ${row.getString("after")}")
            res.put(row)
        }
        return res
    }
}
