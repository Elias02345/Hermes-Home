package dev.hermeshome.app.voice

/** Commands that must work instantly and offline, in German and English. Pure parsing; execution is in Assistant. */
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

        /** Other languages only know how to stop; everything else is a job for Hermes. */
        fun parse(raw: String, lang: String): Intent? = when (lang) {
            "de" -> parse(raw)
            "en" -> english(raw)
            else -> if (Regex("^(stop|stopp|arr[eê]te|stoppe|silence|tais[- ]toi|annule|para|basta|calla|silencio|cancela|merci|gracias)[.!]?$", RegexOption.IGNORE_CASE).matches(raw.trim())) Stop else null
        }

        private val enOnes = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
        private val enTens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

        fun enNumber(s: String): Int? {
            s.toIntOrNull()?.let { return it }
            if (s == "a" || s == "an") return 1
            if (s in listOf("hundred", "a hundred", "one hundred")) return 100
            enOnes.indexOf(s).takeIf { it >= 0 }?.let { return it }
            val p = s.split(' ', '-')
            val ten = enTens.indexOf(p[0]).takeIf { it >= 0 } ?: return null
            return (ten + 2) * 10 + (if (p.size > 1) enOnes.indexOf(p[1]).takeIf { it in 1..9 } ?: return null else 0)
        }

        private val EN = "([0-9]+|a hundred|an?|(?:" + (enTens.joinToString("|")) + ")(?:[ -](?:" + enOnes.subList(1, 10).joinToString("|") + "))?|" + enOnes.sortedByDescending { it.length }.joinToString("|") + ")"

        fun enDuration(t: String): Long? {
            var sec = 0L
            if (Regex("half an hour").containsMatchIn(t)) return 1800
            if (Regex("(an|one) hour and a half|one and a half hours").containsMatchIn(t)) return 5400
            if (Regex("quarter of an hour").containsMatchIn(t)) return 900
            for (m in Regex("$EN (hours?|minutes?|seconds?)\\b").findAll(t)) {
                val n = enNumber(m.groupValues[1]) ?: continue
                sec += n * when (m.groupValues[2][0]) { 'h' -> 3600L; 'm' -> 60L; else -> 1L }
            }
            return sec.takeIf { it > 0 }
        }

        private fun english(raw: String): Intent? {
            val t = raw.lowercase().replace(Regex("[,.!?]"), " ").replace(Regex("\\b(please|just|now)\\b"), " ").replace(Regex("\\s+"), " ").trim()
            if (t.isEmpty()) return null
            if (Regex("^(stop|stop it|quiet|be quiet|shut up|silence|cancel|enough|never mind|nevermind|forget it|nothing|thanks|thank you|that's all)$").matches(t)) return Stop
            if (Regex("^(what time is it|what's the time|what is the time|tell me the time)$").matches(t)) return Time
            if (Regex("^(what day is (it|today)|what's the date( today)?|what is the date( today)?|which day is it)$").matches(t)) return Date
            if (Regex("^(who am i|do you know me|do you recognize me|who is speaking)$").matches(t)) return WhoAmI
            if (Regex("^(turn |switch )?(the |off the )?(screen|display) ?(off|black)?$").matches(t) && ("off" in t || "black" in t)) return ScreenOff
            if (Regex("^(go |show |back |return )*(to )?(the |your )?(dashboard|home screen|main screen)$").matches(t)) return Dashboard
            if (Regex("^(turn |switch )?(the |off the )?(microphone|mic) ?off?$|^mute (the )?(microphone|mic)$|^turn off the (microphone|mic)$").matches(t)) return MicOff
            if ("timer" in t || Regex("\\b(remind|wake) me in\\b").containsMatchIn(t)) {
                val d = enDuration(t)
                if (d == null && Regex("\\b(stop|delete|cancel|clear|remove)\\b").containsMatchIn(t)) return CancelTimer(Regex("(\\w+) timer").find(t)?.groupValues?.get(1).orEmpty().let { if (it in setOf("the", "all", "my", "stop", "cancel", "delete", "clear", "remove", "a")) "" else it })
                if (d == null && Regex("how (long|much time)").containsMatchIn(t)) return TimerLeft
                if (d != null) {
                    val label = Regex("\\bfor (?:the |my )([a-z]+)$").find(t)?.groupValues?.get(1)
                        ?: Regex("\\b([a-z]+) timer\\b").find(t)?.groupValues?.get(1)?.takeIf { it !in setOf("a", "the", "another", "new", "minute", "minutes", "second", "seconds", "hour", "hours", "set", "start") && enNumber(it) == null }
                        ?: Regex("remind me in .*? to (.+)$").find(t)?.groupValues?.get(1)
                    return Timer(d, label.orEmpty().replaceFirstChar { it.uppercase() })
                }
            }
            if (Regex("\\b(alarm|wake me)\\b").containsMatchIn(t)) {
                Regex("(?:at|for) (half past |quarter past |quarter to )?$EN(?:[ :]$EN)?(?: o'clock)? ?(a m|p m|am|pm)?").find(t)?.let { m ->
                    var h = enNumber(m.groupValues[2]) ?: return@let
                    var min = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { enNumber(it) } ?: 0
                    when (m.groupValues[1].trim()) { "half past" -> min = 30; "quarter past" -> min = 15; "quarter to" -> { h -= 1; min = 45 } }
                    val ap = m.groupValues[4].replace(" ", "")
                    if ((ap == "pm" || "evening" in t || "afternoon" in t) && h < 12) h += 12
                    if (ap == "am" && h == 12) h = 0
                    if (h in 0..24 && min in 0..59) return Alarm(h % 24, min, "tomorrow" in t)
                }
            }
            val local = !Regex("\\b(in the|living room|kitchen|bathroom|bedroom|tv|television|everywhere|lamp|lights?)\\b").containsMatchIn(t)
            fun percent(): Int? = Regex("(?:to )?$EN ?(?:%|percent)").find(t)?.let { enNumber(it.groupValues[1]) } ?: Regex("\\bto $EN$").find(t)?.let { enNumber(it.groupValues[1])?.let { n -> if (n <= 10) n * 10 else n } }
            if (local && Regex("\\bvolume\\b|\\blouder\\b|\\bquieter\\b|turn it (up|down)|\\bsofter\\b").containsMatchIn(t)) {
                val p = percent(); val big = if ("much" in t || "a lot" in t) 25 else 10
                return when { p != null -> Volume(p.coerceIn(0, 100), 0); "louder" in t || " up" in t -> Volume(null, big); "quieter" in t || "softer" in t || " down" in t -> Volume(null, -big); else -> null }
            }
            if (local && Regex("\\bbrightness\\b|(screen|display) .*(brighter|darker)|^(brighter|darker)$").containsMatchIn(t)) {
                val p = percent()
                return when { p != null -> Brightness(p.coerceIn(1, 100), 0); "brighter" in t || " up" in t -> Brightness(null, 20); "darker" in t || " down" in t -> Brightness(null, -20); else -> null }
            }
            if (local) {
                if (Regex("^(pause|stop)( the)? ?(music|song|playback)?$").matches(t) || Regex("^music off$").matches(t)) return Media("pause")
                if (Regex("^(resume|continue|keep playing|play on)( the)? ?(music|song|playback)?$").matches(t)) return Media("play")
                if (Regex("^(next|skip)( this| the)? ?(song|track|title)?$").matches(t)) return Media("next")
                if (Regex("^(previous|last)( song| track| title)$|^go back a (song|track)$").matches(t)) return Media("previous")
            }
            return null
        }

        fun parse(raw: String): Intent? {
            val t = raw.lowercase().replace(Regex("[,.!?]"), " ").replace(Regex("\\b(bitte|mal|doch|denn|jetzt)\\b"), " ").replace(Regex("\\s+"), " ").trim()
                // "Timer" spoken the English way; the accusative gives it away.
                .replace(Regex("\\b(einen?|den) (thema|tima)\\b(?=$| auf | für | mit )"), "$1 timer")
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
                        ?: Regex("\\b([a-zäöüß]+)[- ]?timer\\b").find(t)?.groupValues?.get(1)?.takeIf { it !in setOf("einen", "den", "nen", "ein", "neuen", "stell", "stelle", "stellen", "starte", "starten", "setze", "minuten", "stunden", "sekunden") && number(it) == null }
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
