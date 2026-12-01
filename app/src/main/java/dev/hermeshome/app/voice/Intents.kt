package dev.hermeshome.app.voice

/** German commands that must work instantly and offline. Pure parsing; execution is in Assistant. */
sealed interface Intent {
    data object Stop : Intent
    data object Time : Intent
    data object Date : Intent
    data class Timer(val seconds: Long, val label: String) : Intent
    data class CancelTimer(val label: String) : Intent
    data object TimerLeft : Intent
    data class Alarm(val hour: Int, val minute: Int, val tomorrow: Boolean) : Intent
    data class Volume(val percent: Int?, val delta: Int) : Intent
    data class Brightness(val percent: Int?, val delta: Int) : Intent
    data class Media(val action: String) : Intent
    data object ScreenOff : Intent
    data object Dashboard : Intent
    data object WhoAmI : Intent
    data object MicOff : Intent

    companion object {
        private val ones = listOf("null", "ein", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun", "zehn", "elf", "zwölf",
            "dreizehn", "vierzehn", "fünfzehn", "sechzehn", "siebzehn", "achtzehn", "neunzehn")
        private val tens = listOf("zwanzig", "dreißig", "vierzig", "fünfzig", "sechzig", "siebzig", "achtzig", "neunzig")

        fun number(word: String): Int? {
            word.toIntOrNull()?.let { return it }
            var w = word.lowercase().replace("dreissig", "dreißig").replace("fuenf", "fünf").replace("zwoelf", "zwölf")
            if (w in listOf("eins", "eine", "einen", "einer", "einem")) w = "ein"
            if (w == "zwo") w = "zwei"
            if (w == "hundert" || w == "einhundert") return 100
            ones.indexOf(w).takeIf { it >= 0 }?.let { return it }
            for ((i, t) in tens.withIndex()) if (w.endsWith(t)) {
                val rest = w.removeSuffix(t)
                if (rest.isEmpty()) return (i + 2) * 10
                val o = ones.indexOf(rest.removeSuffix("und")).takeIf { rest.endsWith("und") && it in 1..9 } ?: return null
                return (i + 2) * 10 + o
            }
            return null
        }

        private const val N = "([0-9]+|[a-zäöüß]+)"

        /** "zehn Minuten", "1 Stunde und 30 Minuten", "anderthalb Stunden", "eine halbe Stunde". */
        fun duration(t: String): Long? {
            var sec = 0L
            Regex("(anderthalb|eineinhalb) (stunden?|minuten?)").find(t)?.let { return if (it.groupValues[2].startsWith("st")) 5400 else 90 }
            Regex("(dreiviertel|viertel) ?stunde").find(t)?.let { return if (it.groupValues[1] == "viertel") 900 else 2700 }
            if (Regex("halbe[n]? stunde").containsMatchIn(t)) sec += 1800
            if (Regex("halbe[n]? minute").containsMatchIn(t)) sec += 30
            for (m in Regex("$N (stunden?|minuten?|sekunden?)\\b").findAll(t)) {
                val n = number(m.groupValues[1]) ?: continue
                sec += n * when (m.groupValues[2][0] to m.groupValues[2][1]) { 's' to 't' -> 3600L; 'm' to 'i' -> 60L; else -> 1L }
            }
            return sec.takeIf { it > 0 }
        }

        private fun percent(t: String): Int? = Regex("(?:auf )?$N ?(?:%|prozent)").find(t)?.let { number(it.groupValues[1]) }
            ?: Regex("\\bauf $N$").find(t)?.let { number(it.groupValues[1])?.let { n -> if (n <= 10) n * 10 else n } }

        fun parse(raw: String): Intent? {
            val t = raw.lowercase().replace(Regex("[,.!?]"), " ").replace(Regex("\\b(bitte|mal|doch|denn|jetzt)\\b"), " ").replace(Regex("\\s+"), " ").trim()
            if (t.isEmpty()) return null
            if (Regex("^(stopp?|halt|aufhören|hör auf|sei (still|ruhig|leise)|ruhe|abbrechen|abbruch|schluss|schon gut|vergiss es|nichts|danke|egal)( (danke|hermes))?$").matches(t)) return Stop
            if (Regex("^(wie ?spät ist es|wie viel uhr ist es|was ist die uhrzeit|uhrzeit)$").matches(t)) return Time
            if (Regex("^(welcher tag ist (heute|heut)|welches datum (ist|haben wir)( heute)?|der wievielte ist heute|welchen tag haben wir( heute)?)$").matches(t)) return Date
            if (Regex("^(wer bin ich|erkennst du mich|kennst du mich|weißt du wer ich bin)$").matches(t)) return WhoAmI
            if (Regex("^(mach|schalte?)? ?(den )?(bildschirm|display) (aus|schwarz)$").matches(t)) return ScreenOff
            if (Regex("^(geh |zeig |zurück )?(zum |zur |das )?(dashboard|startseite|hauptbildschirm)( zeigen)?$").matches(t)) return Dashboard
            if (Regex("^(mach |schalte? )?(das )?(mikrofon|mikro) (aus|stumm)$").matches(t)) return MicOff

            if ("timer" in t || Regex("\\b(erinnere|weck) mich in\\b").containsMatchIn(t)) {
                if (Regex("\\b(stopp?e?|lösch|lösche|beende|abbrechen|aus|cancel)\\b").containsMatchIn(t) && duration(t) == null)
                    return CancelTimer(Regex("(\\w+)[- ]?timer").find(t)?.groupValues?.get(1).orEmpty().let { if (it in setOf("den", "alle", "meinen", "stopp", "lösche", "der")) "" else it })
                if (Regex("wie (lange|viel zeit)").containsMatchIn(t) && duration(t) == null) return TimerLeft
                duration(t)?.let { d ->
                    val label = Regex("für (?:die |den |das |meine[n]? )?([a-zäöüß]+)$").find(t)?.groupValues?.get(1)?.takeIf { number(it) == null && !it.startsWith("minute") && !it.startsWith("stunde") && !it.startsWith("sekunde") }
                        ?: Regex("\\b([a-zäöüß]+)[- ]?timer\\b").find(t)?.groupValues?.get(1)?.takeIf { it !in setOf("einen", "den", "nen", "ein", "neuen", "minuten", "stunden", "sekunden") && number(it) == null }
                        ?: Regex("erinnere mich in .*? (?:an|daran) (.+)$").find(t)?.groupValues?.get(1)
                    return Timer(d, label.orEmpty().replaceFirstChar { it.uppercase() })
                }
            }
            if (Regex("\\b(wecker|weck mich|wecke mich)\\b").containsMatchIn(t)) {
                Regex("um (halb |viertel nach |viertel vor )?$N(?: uhr)?(?: $N)?").find(t)?.let { m ->
                    var h = number(m.groupValues[2]) ?: return@let
                    var min = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { number(it) } ?: 0
                    when (m.groupValues[1].trim()) { "halb" -> { h -= 1; min = 30 }; "viertel nach" -> min = 15; "viertel vor" -> { h -= 1; min = 45 } }
                    if ("abend" in t && h < 12) h += 12
                    if (h in 0..24 && min in 0..59) return Alarm(h % 24, min, "morgen" in t && "morgens" !in t || "morgen früh" in t)
                }
            }
            // Other speakers or rooms are a job for Hermes.
            val local = !Regex("\\b(im|in der|in dem|wohnzimmer|küche|bad|schlafzimmer|fernseher|tv|überall|lampe|licht)\\b").containsMatchIn(t)
            if (local && Regex("lautstärke|\\blauter\\b|\\bleiser\\b").containsMatchIn(t)) {
                val p = percent(t)
                return when { p != null -> Volume(p.coerceIn(0, 100), 0); "lauter" in t -> Volume(null, if ("viel" in t) 25 else 10); "leiser" in t -> Volume(null, if ("viel" in t) -25 else -10); else -> null }
            }
            if (local && Regex("helligkeit|(bildschirm|display) .*(heller|dunkler)").containsMatchIn(t)) {
                val p = percent(t)
                return when { p != null -> Brightness(p.coerceIn(1, 100), 0); "heller" in t -> Brightness(null, 20); "dunkler" in t -> Brightness(null, -20); else -> null }
            }
            if (local) {
                if (Regex("^(musik )?(pause|pausiere?n?|anhalten)( die)?( musik)?$").matches(t) || Regex("^(stopp?e?|halte) (die )?musik( an)?$").matches(t) || Regex("^musik (aus|stopp?)$").matches(t)) return Media("pause")
                if (Regex("^(musik )?(weiter|fortsetzen)( spielen)?$").matches(t) || Regex("^spiel(e)? weiter$").matches(t)) return Media("play")
                if (Regex("^(nächste[rns]?|überspringe?n?)( (lied|titel|song))?$").matches(t) || t == "skip") return Media("next")
                if (Regex("^(vorherige[rns]?|letzte[rns]?|zurück)( (lied|titel|song))$").matches(t)) return Media("previous")
            }
            return null
        }
    }
}
