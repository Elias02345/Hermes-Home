package dev.hermeshome.app.voice

/** Pure text helpers, covered by unit tests. */
object TextTools {
    /** Short utterances: trust the German model unless both heard nearly the same. */
    fun pick(best: String, german: String): String {
        val words = best.trim().split(' ').size
        if (german.none { it.isLetter() } || words > 3) return best
        val a = best.lowercase().filter { it.isLetter() }; val b = german.lowercase().filter { it.isLetter() }
        return if (a == b) best else german
    }

    fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    private fun norm(s: String) = s.lowercase().replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
        .replace(Regex("[^a-z0-9]"), "")

    /** Spellings a German recognizer produces for the same sound. */
    private fun sound(s: String) = norm(s).replace(Regex("^(hay|hei|hai|hej|hi|he|ey|ei|eh|hallo|ok|okay)(?=h)"), "hey")
        .replace("rr", "r").replace("mm", "m").replace("ie", "i").replace("z", "s").replace("ss", "s")

    /**
     * Finds the wake phrase in recognized text. Returns the text after it, or null.
     * The last name of the phrase ("hermes") must match closely, the greeting loosely.
     */
    fun afterWake(text: String, phrase: String): String? {
        val target = sound(phrase.replace(" ", ""))
        if (target.length < 4) return null
        val name = norm(phrase.trim().substringAfterLast(' '))
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            // The recognizer sometimes glues the command to the name: "Hermesstopp".
            .flatMap { w -> if (name.length >= 4 && w.length > name.length + 2 && w.startsWith(name, true)) listOf(w.take(name.length), w.drop(name.length)) else listOf(w) }
        for (start in words.indices) for (len in 3 downTo 1) {
            if (start + len > words.size) continue
            val joined = words.subList(start, start + len).joinToString("") { norm(it) }
            val limit = if (target.length >= 8) 2 else 1
            val lastWord = norm(words[start + len - 1])
            val nameOk = name.length < 4 || distance(lastWord.takeLast(name.length + 1), name) <= 2 || distance(lastWord, name) <= 1
            // "der Hermes-Bote" must not pass as "hey Hermes".
            val greetOk = name.length >= target.length || sound(joined).take(2) == target.take(2)
            if (nameOk && greetOk && distance(sound(joined), target) <= limit && !(len == 1 && joined.length < target.length - 2))
                return words.drop(start + len).joinToString(" ").trim(' ', ',', '.', '!', '?')
        }
        return null
    }

    /** Removes a wake phrase left at the beginning of a command. */
    fun stripWake(text: String, phrase: String): String {
        val head = text.trim().split(Regex("\\s+")).take(4).joinToString(" ")
        val rest = afterWake(head, phrase)
        if (rest != null) {
            val tail = text.trim().split(Regex("\\s+")).drop(4).joinToString(" ")
            return listOf(rest, tail).filter { it.isNotEmpty() }.joinToString(" ").trim(' ', ',', '.')
        }
        val name = norm(phrase.trim().substringAfterLast(' '))
        val first = text.trim().substringBefore(' ')
        val f = norm(first)
        // Also a cut-off rest of the name, like "mes" from "Hermes".
        val rest2 = f.length in 2..name.length && f.length < name.length && name.endsWith(f) && f !in setOf("es", "er", "an", "in")
        return if (name.length >= 4 && (distance(f, name) <= 1 || rest2)) text.trim().removePrefix(first).trim(' ', ',', '.') else text.trim()
    }

    private val emoji = Regex("[\\p{So}\\p{Sk}\\x{1F000}-\\x{1FAFF}\\x{FE0F}\\x{200D}]")

    /** Markdown, links and symbols that must not be read aloud. */
    fun speakable(s: String): String = s
        .replace(Regex("```[\\s\\S]*?(```|$)"), " ")
        .replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        .replace(Regex("https?://\\S+"), " ")
        .replace(Regex("(?m)^\\s*[-*•]\\s+"), "")
        .replace(Regex("(?m)^#+\\s*"), "")
        .replace(Regex("[*_`#|>~]"), "")
        .replace(Regex("(\\d)\\s*°\\s*C\\b"), "$1 Grad").replace("°", " Grad")
        .replace(Regex("(\\d)\\s*%"), "$1 Prozent")
        .replace(Regex("(\\d)\\s*€"), "$1 Euro")
        .replace(Regex("(\\d{1,2}):00 Uhr"), "$1 Uhr").replace(Regex("(\\d{1,2}):(\\d{2}) Uhr"), "$1 Uhr $2").replace(Regex("\\b(\\d{1,2}):(\\d{2})\\b"), "$1 Uhr $2")
        .replace(emoji, "")
        .replace(Regex("\\s+"), " ").trim()

    private val abbreviations = setOf("z", "b", "d", "h", "u", "a", "ca", "bzw", "usw", "dr", "nr", "st", "str", "evtl", "ggf", "inkl", "max", "min", "mr", "prof", "vgl")

    /** Splits finished sentences off a growing text. Returns them and how many characters were consumed. */
    fun sentences(text: String, from: Int, final: Boolean, eager: Boolean): Pair<List<String>, Int> {
        val out = ArrayList<String>()
        var start = from
        var i = from
        while (i < text.length) {
            val c = text[i]
            val next = text.getOrNull(i + 1)
            val ends = when {
                c == '\n' -> true
                c in "!?…" -> next == null && final || next?.isWhitespace() == true || next == '"'
                c == '.' || c == ':' -> {
                    val before = text.substring(start, i).takeLastWhile { it.isLetter() }.lowercase()
                    val digit = text.getOrNull(i - 1)?.isDigit() == true
                    next?.isWhitespace() == true && before !in abbreviations && !(digit && c == '.' && i + 2 < text.length && text[i + 2].isLetterOrDigit()) && !(digit && i + 2 >= text.length)
                }
                // Let the first words start early: a clause is enough.
                c == ',' && eager && out.isEmpty() && i - start >= 28 -> next?.isWhitespace() == true
                else -> false
            }
            if (ends) {
                text.substring(start, i + 1).trim().takeIf { s -> s.any { it.isLetterOrDigit() } }?.let { out.add(it) }
                start = i + 1
            }
            i++
        }
        if (final && start < text.length) {
            text.substring(start).trim().takeIf { s -> s.any { it.isLetterOrDigit() } }?.let { out.add(it) }
            start = text.length
        }
        return out to start
    }
}
