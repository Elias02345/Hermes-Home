package dev.hermeshome.app

import dev.hermeshome.app.voice.Intent
import dev.hermeshome.app.voice.People
import dev.hermeshome.app.voice.TextTools
import org.junit.Assert.*
import org.junit.Test

class TextTest {
    @Test fun shortUtterancesStayGerman() {
        assertEquals("Hallo", TextTools.pick("Hello?", "Hallo"))
        assertEquals("Licht an.", TextTools.pick("Licht an.", "licht an"))
        assertEquals("Hello?", TextTools.pick("Hello?", ""))
        assertEquals("Schalte das Licht im Flur ein.", TextTools.pick("Schalte das Licht im Flur ein.", "schalte das nicht im flur ein"))
    }

    private val p = "hey hermes"

    @Test fun wakePhrase() {
        for (s in listOf("hey hermes", "Hey Hermes", "Hei Hermes,", "hey hermis", "He Hermes", "heyhermes", "Ey Hermes", "Hi Hermes", "Hey Hermés"))
            assertNotNull(s, TextTools.afterWake(s, p))
        assertEquals("mach das Licht an", TextTools.afterWake("Hey Hermes, mach das Licht an", p))
        for (s in listOf("der Hermes Bote war da", "hey Thomas", "Hermes hat geklingelt", "hermetisch verriegelt", "hey her damit", "das ist ein normaler Satz", ""))
            assertNull(s, TextTools.afterWake(s, p))
        assertEquals("stopp", TextTools.stripWake("Hey, Hermesstopp", p))
        assertNotNull(TextTools.afterWake("ok Jarvis wie geht es", "ok jarvis"))
    }

    @Test fun stripWake() {
        assertEquals("wie spät ist es", TextTools.stripWake("Hermes, wie spät ist es", p))
        assertEquals("wie spät ist es", TextTools.stripWake("hey hermes wie spät ist es", p))
        assertEquals("spiel Musik von Hermes House Band in der Küche", TextTools.stripWake("spiel Musik von Hermes House Band in der Küche", p))
    }

    @Test fun speakable() {
        assertEquals("Das ist wichtig.", TextTools.speakable("**Das** ist `wichtig`."))
        assertEquals("Siehe hier.", TextTools.speakable("Siehe [hier](https://x.de)."))
        assertEquals("Es sind 21 Grad und 40 Prozent.", TextTools.speakable("Es sind 21 °C und 40 %."))
        assertEquals("Um 7 Uhr 30 geht es los", TextTools.speakable("Um 07:30 geht es los").replace("07", "7"))
        assertEquals("Fertig!", TextTools.speakable("Fertig! 🎉👍"))
        assertEquals("Milch Brot", TextTools.speakable("- Milch\n- Brot"))
    }

    @Test fun sentenceStream() {
        val (a, n) = TextTools.sentences("Das ist der erste Satz. Und der zwei", 0, false, true)
        assertEquals(listOf("Das ist der erste Satz."), a)
        val (b, m) = TextTools.sentences("Das ist der erste Satz. Und der zweite ist da.", n, true, false)
        assertEquals(listOf("Und der zweite ist da."), b)
        assertEquals("Das ist der erste Satz. Und der zweite ist da.".length, m)
        assertEquals(1, TextTools.sentences("Das kostet ca. 5 Euro, z. B. im Laden um die Ecke. ", 0, false, false).first.size)
        assertEquals(1, TextTools.sentences("Am 3. Mai ist es so weit. ", 0, false, false).first.size)
        assertTrue(TextTools.sentences("Version 2.5 ist", 0, false, false).first.isEmpty())
    }

    private fun i(s: String) = Intent.parse(s)

    @Test fun intents() {
        assertEquals(Intent.Stop, i("Stopp!")); assertEquals(Intent.Stop, i("Danke, Hermes")); assertEquals(Intent.Stop, i("hör auf"))
        assertNull(i("Stopp den Saugroboter in der Küche"))
        assertEquals(Intent.Time, i("Wie spät ist es?"))
        assertEquals(Intent.Timer(600, "Nudeln"), i("Stell einen Timer auf zehn Minuten für die Nudeln"))
        assertEquals(Intent.Timer(5400, ""), i("Timer anderthalb Stunden"))
        assertEquals(Intent.Timer(5400, ""), i("Stell einen Timer auf eine Stunde und 30 Minuten"))
        assertEquals(Intent.Timer(90, "Eier"), i("Eier-Timer 90 Sekunden"))
        assertEquals(Intent.Timer(1500, ""), i("Stelle einen Timer für fünfundzwanzig Minuten"))
        assertEquals(Intent.TimerLeft, i("Wie lange läuft der Timer noch?"))
        assertTrue(i("Lösche den Timer") is Intent.CancelTimer)
        assertEquals(Intent.Alarm(6, 30, false), i("Weck mich um halb sieben"))
        assertEquals(Intent.Alarm(7, 15, true), i("Stell den Wecker morgen früh um 7 Uhr 15"))
        assertEquals(Intent.Volume(40, 0), i("Lautstärke auf 40 Prozent")); assertEquals(Intent.Volume(null, 10), i("mach lauter")); assertEquals(Intent.Volume(50, 0), i("Lautstärke auf fünf"))
        assertNull(i("Mach die Musik im Wohnzimmer lauter"))
        assertEquals(Intent.Media("pause"), i("Pause")); assertEquals(Intent.Media("next"), i("Nächstes Lied"))
        assertEquals(Intent.ScreenOff, i("Mach den Bildschirm aus")); assertEquals(Intent.WhoAmI, i("Wer bin ich?"))
        assertNull(i("Wie wird das Wetter morgen?")); assertNull(i("Erstelle eine Automation für die Rollläden"))
        assertEquals(21, Intent.number("einundzwanzig")); assertEquals(100, Intent.number("hundert")); assertNull(Intent.number("haus"))
    }

    @Test fun speakerDecision() {
        assertEquals("sure", People.decide(0.7f, 0.4f, 2f, 0.55f))
        assertEquals("likely", People.decide(0.7f, 0.68f, 2f, 0.55f))      // too close to the next person
        assertEquals("likely", People.decide(0.6f, 0.1f, 0.9f, 0.55f))      // short clip needs more
        assertEquals("unknown", People.decide(0.3f, 0.1f, 3f, 0.55f))
        assertNotEquals("sure", People.decide(0.95f, 0f, 0.4f, 0.55f))
    }
}
