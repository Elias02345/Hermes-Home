package dev.hermeshome.app.voice

import dev.hermeshome.app.core.Prefs

/**
 * Wake words in recognized text. Any word works; the presets also know how recognizers like to misspell them.
 * A name with a greeting counts anywhere, a bare name only at the start of what somebody says: "Computer, Licht an"
 * wakes, "der Computer ist kaputt" does not. A full stop in the recognized text starts a new sentence.
 */
object Wake {
    /** Measured with German and English voices on the small model that runs on the device. */
    private val spellings = mapOf(
        "hermes" to listOf("hermis", "ermes", "hermess", "hermés"),
        "jarvis" to listOf("javis", "jarwis", "jahwes", "jahves", "jawis", "jervis", "tscharvis", "dscharvis", "charvis", "jarvice"),
        "computer" to listOf("komputer", "kompjuter", "computa"),
        "echo" to listOf("ecco", "ekko", "ecko", "eco"),
        "nova" to listOf("nowa", "nowah"),
        "athena" to listOf("atena", "athina", "athene"),
        "atlas" to listOf("atlass"),
        "luna" to listOf("lunah", "loona"),
        "phoenix" to listOf("fenix", "phonix", "phonex", "fönix", "phönix"),
        "friday" to listOf("fridey", "freday", "fraiday", "freidey"),
    )
    val presets: List<String> = spellings.keys.toList()
    private val greetings = setOf("hey", "hay", "hei", "hai", "hej", "hi", "he", "ey", "ei", "eh", "hallo", "hello", "hola", "salut", "ok", "okay", "okey")
    private val fillers = setOf("ah", "aeh", "aehm", "ehm", "uh", "um", "hm", "so", "na", "also", "und", "and", "oh")

    fun norm(s: String) = s.lowercase().replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss").replace(Regex("[^a-z0-9]"), "")

    fun words(): List<String> = Prefs.wakeWords.split(',')
        .map { it.trim().lowercase() }.filter { it.length >= 3 }.distinct().ifEmpty { listOf("hermes") }

    fun shown(): String = words().first().let { w ->
        val s = w.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
        if (' ' in w || Prefs.wakeBare) s else "Hey $s"
    }

    /** [fresh]: the text begins where somebody began to speak. */
    fun after(text: String, fresh: Boolean = true): String? = after(text, words(), Prefs.wakeBare, fresh)
    /** Known to contain a wake word somewhere: the command behind the last one. */
    fun behind(text: String): String? {
        val raw = text.trim().split(Regex("\\s+"))
        val i = raw.indexOfLast { w -> words().any { like(norm(w), it.substringAfterLast(' ')) } }
        return if (i < 0) null else raw.drop(i + 1).joinToString(" ").trim(' ', ',', '.', '!', '?', ':')
    }
    /** The configured word that occurs in a text. */
    fun which(text: String): String = words().firstOrNull { n -> text.split(Regex("\\s+")).any { like(norm(it), n.substringAfterLast(' ')) } || after(text, listOf(n), Prefs.wakeBare) != null }.orEmpty()
    fun strip(text: String): String = strip(text, words(), Prefs.wakeBare)
    /** The assistant's own answer contains a wake word and must not wake it. */
    fun mentions(text: String): Boolean = text.split(Regex("\\s+")).any { w -> words().any { n -> like(norm(w), n.substringAfterLast(' ')) } }

    /** Something in the text is at least half the word, also when the recognizer tore it apart. */
    fun resembles(text: String, name: String): Boolean {
        val n = norm(name.substringAfterLast(' '))
        val w = text.split(' ').map { norm(it) }.filter { it.isNotEmpty() }
        return (w + w.zipWithNext { a, b -> a + b }).any { it.length >= 3 && TextTools.distance(it, n) <= n.length / 2 && kotlin.math.abs(it.length - n.length) <= n.length / 2 }
    }

    fun sounds(word: String, name: String): Boolean {
        val w = norm(word); val n = norm(name)
        return like(w, name) || w.length > n.length && (w.endsWith(n) || w.startsWith(n)) || w.length >= n.length - 1 && TextTools.distance(w, n) <= 2 && w.firstOrNull() in setOf(n.first(), 'e', 'a')
    }

    /** Learned on this device: how the recognizer writes a word when the people here say it. */
    @Volatile var learned: Map<String, Set<String>> = emptyMap()

    private fun like(word: String, name: String): Boolean {
        val n = norm(name)
        if (word == n || learned[name]?.contains(word) == true || spellings[name]?.any { norm(it) == word } == true) return true
        val off = when { n.length >= 8 -> 2; n.length >= 5 -> 1; else -> 0 }
        return off > 0 && word.length >= n.length - 1 && word.first() == n.first() && TextTools.distance(word, n) <= off
    }

    /** Text after the wake word, or null when there is none. */
    fun after(text: String, names: List<String>, bare: Boolean, fresh: Boolean = true): String? {
        val raw = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (raw.isEmpty()) return null
        for (name in names) {
            if (' ' in name) { TextTools.afterWake(raw.takeLast(8).joinToString(" "), name)?.let { return it }; continue }
            val n = norm(name)
            // Recognizers glue things together: "Heyathena", "Hermesstopp".
            val words = raw.flatMap { w ->
                val x = norm(w); val g = greetings.firstOrNull { it.length >= 2 && x.startsWith(it) && like(x.drop(it.length), name) && x.length > it.length + 2 }
                when {
                    g != null -> listOf(w.take(g.length), w.drop(g.length))
                    n.length >= 5 && x.length > n.length + 2 && x.startsWith(n) -> listOf(w.take(n.length), w.drop(n.length))
                    else -> listOf(w)
                }
            }
            fun rest(i: Int) = words.drop(i + 1).joinToString(" ").trim(' ', ',', '.', '!', '?', ':')
            // Only the latest words: an old mention must not count again.
            for (i in maxOf(1, words.size - 8) until words.size) if (norm(words[i - 1]) in greetings && like(norm(words[i]), name)) return rest(i)
            if (bare) {
                val i = words.indexOfFirst { norm(it) !in fillers }
                if (fresh && i in 0..1 && norm(words[i]).isNotEmpty() && like(norm(words[i]), name)) return rest(i)
                for (k in maxOf(1, words.size - 8) until words.size) if (words[k - 1].lastOrNull()?.let { it in ".!?" } == true && like(norm(words[k]), name)) return rest(k)
            }
        }
        return null
    }

    /** Removes a wake word left at the beginning of a command. */
    fun strip(text: String, names: List<String>, bare: Boolean): String {
        val words = text.trim().split(Regex("\\s+"))
        val head = words.take(4).joinToString(" ")
        val rest = after(head, names, true) ?: return names.fold(text.trim()) { t, n -> if (bare || ' ' in n) t else TextTools.stripWake(t, "hey $n") }
        return listOf(rest, words.drop(4).joinToString(" ")).filter { it.isNotEmpty() }.joinToString(" ").trim(' ', ',', '.')
    }
}
