package dev.hermeshome.app.core

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/**
 * Language of the device: what it shows, speaks and listens for. German is the source text; other languages come from
 * assets/i18n/<code>.json. A language without its own texts shows English but is spoken and understood as chosen.
 */
object Lang {
    /** Languages with a wake word model that runs on the device. */
    val all = linkedMapOf("de" to "Deutsch", "en" to "English", "fr" to "Français", "es" to "Español")
    private var dict: Map<String, String> = emptyMap()
    private var loaded = ""

    /**
     * Measured: for these the small model that knows one language beats the big ones that know many (they slip into
     * English with quiet or distant voices). It has the text the moment somebody stops talking.
     */
    private val smallIsBetter = setOf("de")
    val smallFirst: Boolean get() = code in smallIsBetter && Prefs.placeStt == "auto"

    val code: String get() = Prefs.language.takeIf { it in all } ?: Locale.getDefault().language.takeIf { it in all } ?: "en"
    val locale: Locale get() = Locale.forLanguageTag(code)

    fun load(ctx: Context) {
        val want = if (code == "de") "" else if (runCatching { ctx.assets.open("i18n/$code.json").close() }.isSuccess) code else "en"
        if (want == loaded) return
        loaded = want
        dict = if (want.isEmpty()) emptyMap() else runCatching {
            val o = JSONObject(ctx.assets.open("i18n/$want.json").reader().readText())
            o.keys().asSequence().associateWith { o.getString(it) }
        }.getOrDefault(emptyMap())
    }

    /** `{0}`, `{1}` … are replaced after translation. */
    fun tr(de: String, vararg args: Any?): String {
        var s = dict[de] ?: de
        args.forEachIndexed { i, a -> s = s.replace("{$i}", a.toString()) }
        return s
    }
}

fun tr(de: String, vararg args: Any?) = Lang.tr(de, *args)
