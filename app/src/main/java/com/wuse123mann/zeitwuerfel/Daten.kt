package com.wuse123mann.zeitwuerfel

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Ein Wechsel: ab [zeit] (Unix-Sekunden) läuft [projekt]. Name und Farbe werden beim
 *  Speichern festgehalten, damit spätere Umbenennungen die Vergangenheit nicht verändern. */
data class Ereignis(
    val id: Long,
    val zeit: Long,
    val seite: Int,
    val projekt: String,
    val farbe: Int,
    val pause: Boolean,
)

/** Ein Zeitabschnitt zwischen zwei Wechseln. */
data class Abschnitt(
    val ereignis: Ereignis,
    val start: Long,
    val ende: Long,
    val laeuft: Boolean,
) {
    val dauer get() = ende - start
}

/** Eine Tätigkeit (bzw. ein Projekt) am Buzzer; [gruppe] = Index in den Gruppen, -1 = keine. */
data class Seite(val name: String, val farbe: Int, val gruppe: Int = -1)

/** Obere Ebene am Buzzer: nur zum Auswählen, darauf wird nie gebucht. */
data class Gruppe(val name: String, val farbe: Int)

/** Trenner zwischen Gruppe und Tätigkeit in gespeicherten Namen: „Support › Hardware“. */
const val TRENNER = " › "

/** „Support › Hardware“ → („Support“, „Hardware“); ohne Gruppe → („“, Name). */
fun teileName(name: String): Pair<String, String> {
    val i = name.indexOf(TRENNER)
    return if (i < 0) "" to name else name.substring(0, i) to name.substring(i + TRENNER.length)
}

object Farben {
    /**
     * Kräftige Farben wie bei WLED (Schnellfarben dort: FF0000, FFA000, FFC800, 08FF00, 00FFC8,
     * 0000FF, …). Am Ring wird nur noch die WLED-Gammakorrektur (2,8) gerechnet.
     * Reihenfolge wie früher: Rot, Orange, Gelb, Hellgrün, Grün, Türkis, Hellblau, Blau, Violett,
     * Lila, Pink, Grau.
     */
    val auswahl = listOf(
        0xFFFF0000, 0xFFFFA000, 0xFFFFC800, 0xFF80FF00, 0xFF08FF00, 0xFF00FFC8,
        0xFF0090FF, 0xFF0000FF, 0xFFA000FF, 0xFFD800FF, 0xFFFF00A0, 0xFF8C8C8C,
    ).map { it.toInt() }

    /** Erste WLED-Fassung von Violett/Lila (am Ring zu blau) → neue Werte. */
    val violettAlt = mapOf(0xFF8000FF.toInt() to 0xFFA000FF.toInt(), 0xFFC000FF.toInt() to 0xFFD800FF.toInt())

    /** Die früheren Bildschirmfarben – werden einmalig auf die neuen umgestellt. */
    val alt = listOf(
        0xFFE64646, 0xFFF08C28, 0xFFF0C814, 0xFF8CD23C, 0xFF3CC85A, 0xFF28C8B4,
        0xFF32AAF0, 0xFF4A7CF0, 0xFF7850E6, 0xFFAA32DC, 0xFFE63CA0, 0xFF8C8C8C,
    ).map { it.toInt() }
}

/** Die Projekte am Buzzer-Ring (2–12), plus Einstellungen. */
class Einstellungen(context: Context) {
    companion object {
        const val MIN_PROJEKTE = 2
        const val MAX_PROJEKTE = 24
        const val MAX_GRUPPEN = 8
    }

    private val p = context.getSharedPreferences("einstellungen", Context.MODE_PRIVATE)

    init {
        // Einmalig: alte Bildschirmfarben auf die WLED-Farben umstellen (gleiche Stelle in der Liste)
        if (!p.getBoolean("wledFarben", false)) {
            val e = p.edit()
            for (i in 0 until MAX_PROJEKTE) {
                if (!p.contains("farbe$i")) continue
                val k = Farben.alt.indexOf(p.getInt("farbe$i", 0))
                if (k >= 0) e.putInt("farbe$i", Farben.auswahl[k])
            }
            if (p.contains("pausenFarbe")) {
                val k = Farben.alt.indexOf(p.getInt("pausenFarbe", 0))
                if (k >= 0) e.putInt("pausenFarbe", Farben.auswahl[k])
            }
            e.putBoolean("wledFarben", true).apply()
        }
        if (!p.getBoolean("wledFarben2", false)) {
            val e = p.edit()
            for (i in 0 until MAX_PROJEKTE) {
                if (!p.contains("farbe$i")) continue
                Farben.violettAlt[p.getInt("farbe$i", 0)]?.let { e.putInt("farbe$i", it) }
            }
            if (p.contains("pausenFarbe")) Farben.violettAlt[p.getInt("pausenFarbe", 0)]?.let { e.putInt("pausenFarbe", it) }
            e.putBoolean("wledFarben2", true).apply()
        }
    }

    private val standard = listOf(
        Seite("Projekt A", Farben.auswahl[0]),
        Seite("Projekt B", Farben.auswahl[4]),
        Seite("Projekt C", Farben.auswahl[7]),
        Seite("Besprechung", Farben.auswahl[2]),
        Seite("E-Mails", Farben.auswahl[9]),
        Seite("Pause", Farben.auswahl[11]),
    )

    /** Anzahl der Projekte am Ring (2–12). */
    var anzahl: Int
        get() = p.getInt("anzahl", 6).coerceIn(MIN_PROJEKTE, MAX_PROJEKTE)
        private set(v) = p.edit().putInt("anzahl", v).apply()

    fun seiten(): List<Seite> = (0 until anzahl).map {
        Seite(
            p.getString("name$it", null) ?: standard.getOrNull(it)?.name ?: "Projekt ${it + 1}",
            p.getInt("farbe$it", standard.getOrNull(it)?.farbe ?: Farben.auswahl[it % Farben.auswahl.size]),
            p.getInt("gruppe$it", -1),
        )
    }

    fun speichereSeite(i: Int, s: Seite) =
        p.edit().putString("name$i", s.name).putInt("farbe$i", s.farbe).putInt("gruppe$i", s.gruppe).apply()

    /** Neue Tätigkeit hinten anhängen (in [gruppe]), in einer Farbe, die noch nicht vergeben ist. */
    fun projektHinzufuegen(gruppe: Int = -1): Boolean {
        val n = anzahl
        if (n >= MAX_PROJEKTE) return false
        val belegt = seiten().map { it.farbe }.toSet()
        val farbe = gruppen().getOrNull(gruppe)?.farbe
            ?: Farben.auswahl.firstOrNull { it !in belegt } ?: Farben.auswahl[n % Farben.auswahl.size]
        speichereSeite(n, Seite(if (gruppe >= 0) "Tätigkeit ${n + 1}" else "Projekt ${n + 1}", farbe, gruppe))
        anzahl = n + 1
        return true
    }

    // ---------------------------------------------------------------- Gruppen (zwei Ebenen)
    fun gruppen(): List<Gruppe> = (0 until p.getInt("gAnzahl", 0).coerceIn(0, MAX_GRUPPEN)).map {
        Gruppe(p.getString("gName$it", null) ?: "Gruppe ${it + 1}", p.getInt("gFarbe$it", Farben.auswahl[it % 11]))
    }

    fun speichereGruppe(i: Int, g: Gruppe) =
        p.edit().putString("gName$i", g.name).putInt("gFarbe$i", g.farbe).apply()

    fun gruppeHinzufuegen(): Boolean {
        val n = gruppen().size
        if (n >= MAX_GRUPPEN) return false
        speichereGruppe(n, Gruppe("Gruppe ${n + 1}", Farben.auswahl[(n * 3) % 11]))
        p.edit().putInt("gAnzahl", n + 1).apply()
        return true
    }

    /** Gruppe löschen; ihre Tätigkeiten bleiben, nur ohne Gruppe. */
    fun gruppeLoeschen(g: Int) {
        val liste = gruppen().toMutableList()
        if (g !in liste.indices) return
        liste.removeAt(g)
        liste.forEachIndexed { k, x -> speichereGruppe(k, x) }
        p.edit().putInt("gAnzahl", liste.size).apply()
        seiten().forEachIndexed { i, s ->
            when {
                s.gruppe == g -> speichereSeite(i, s.copy(gruppe = -1))
                s.gruppe > g -> speichereSeite(i, s.copy(gruppe = s.gruppe - 1))
            }
        }
    }

    /** Name, wie er gebucht wird: mit Gruppe davor („Support › Hardware“). */
    fun buchungsName(i: Int): String {
        if (i == pauseSeite) return "Pause"
        val s = seiten().getOrNull(i) ?: return "Projekt ${i + 1}"
        val g = gruppen().getOrNull(s.gruppe)
        return if (g != null) "${g.name}$TRENNER${s.name}" else s.name
    }

    /** Vorlage: Gruppen und Tätigkeiten aus der Buchungstabelle (ersetzt die bisherigen). */
    fun vorlageUebernehmen() {
        val gruppen = listOf(
            Gruppe("Allgemeines", Farben.auswahl[6]),
            Gruppe("Support", Farben.auswahl[4]),
            Gruppe("Shared Service", Farben.auswahl[8]),
            Gruppe("Projekte", Farben.auswahl[1]),
        )
        val taetigkeiten = listOf(
            0 to "Allgemeine Tätigkeiten", 0 to "Regeltermine", 0 to "Asset und Lagerverwaltung", 0 to "Patchmanagement",
            1 to "Allgemein", 1 to "Hardware", 1 to "virtuell", 1 to "Software",
            2 to "JSD", 2 to "Zagreb", 2 to "Atlassian",
            3 to "Allgemein", 3 to "Softwarepaketierung (AAS-OP-IT)", 3 to "Hardwaretausch", 3 to "Inventur",
        )
        val e = p.edit()
        gruppen.forEachIndexed { i, g -> e.putString("gName$i", g.name).putInt("gFarbe$i", g.farbe) }
        e.putInt("gAnzahl", gruppen.size)
        // Tätigkeiten einer Gruppe: Farbtöne leicht um die Gruppenfarbe verteilt (am Ring unterscheidbar)
        taetigkeiten.forEachIndexed { i, (g, name) ->
            val inGruppe = taetigkeiten.filter { it.first == g }
            val k = taetigkeiten.take(i).count { it.first == g }
            val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(gruppen[g].farbe, it) }
            val farbe = android.graphics.Color.HSVToColor(
                floatArrayOf(((hsv[0] + (k - (inGruppe.size - 1) / 2f) * 16f) % 360f + 360f) % 360f, 1f, 1f)
            )
            e.putString("name$i", name).putInt("farbe$i", farbe).putInt("gruppe$i", g)
        }
        val pause = taetigkeiten.size
        e.putString("name$pause", "Pause").putInt("farbe$pause", Farben.auswahl[11]).putInt("gruppe$pause", -1)
        for (i in pause + 1 until MAX_PROJEKTE) e.remove("name$i").remove("farbe$i").remove("gruppe$i")
        e.putInt("anzahl", pause + 1).putInt("pause", pause).apply()
    }

    /** Projekt [i] löschen; die dahinter rücken nach. Die bisherigen Zeiten bleiben erhalten. */
    fun projektLoeschen(i: Int): Boolean {
        val liste = seiten().toMutableList()
        if (liste.size <= MIN_PROJEKTE || i !in liste.indices) return false
        liste.removeAt(i)
        liste.forEachIndexed { k, s -> speichereSeite(k, s) }
        p.edit().remove("name${liste.size}").remove("farbe${liste.size}").remove("gruppe${liste.size}").apply()
        anzahl = liste.size
        val ps = pauseSeite
        pauseSeite = when {
            ps == i -> liste.size - 1
            ps > i -> ps - 1
            else -> ps
        }
        return true
    }

    /** Alle Tätigkeiten ohne Gruppe löschen (das Stopp-Feld bleibt). Erfasste Zeiten bleiben im Verlauf. */
    fun ohneGruppeLoeschen(): Int {
        val gruppenAnzahl = gruppen().size
        val ps = pauseSeite
        val alle = seiten()
        val bleiben = alle.indices.filter { it == ps || alle[it].gruppe in 0 until gruppenAnzahl }
        if (bleiben.size < MIN_PROJEKTE) return 0
        val e = p.edit()
        bleiben.forEachIndexed { k, i ->
            val s = alle[i]
            e.putString("name$k", s.name).putInt("farbe$k", s.farbe).putInt("gruppe$k", s.gruppe)
        }
        for (k in bleiben.size until MAX_PROJEKTE) e.remove("name$k").remove("farbe$k").remove("gruppe$k")
        e.putInt("anzahl", bleiben.size).putInt("pause", bleiben.indexOf(ps)).apply()
        return alle.size - bleiben.size
    }

    /** Das Projekt, das am Buzzer „Stopp“ bedeutet (zählt nicht). */
    var pauseSeite: Int
        get() = p.getInt("pause", 5).coerceIn(0, anzahl - 1)
        set(v) = p.edit().putInt("pause", v).apply()

    /** Farbsättigung am Ring in % (100 = Weißanteil ganz abziehen, satte Farben). */
    var buzzerSaettigung: Int
        get() = p.getInt("saettigung", 100)
        set(v) = p.edit().putInt("saettigung", v).apply()

    /** Laufendes Projekt: ganzer Ring (true) oder nur sein Abschnitt. */
    var buzzerLaufendGanz: Boolean
        get() = p.getBoolean("laufendGanz", true)
        set(v) = p.edit().putBoolean("laufendGanz", v).apply()

    /** Beim Drehen: ganzer Ring in der Farbe des gewählten Projekts (true) oder alle Abschnitte. */
    var buzzerAuswahlGanz: Boolean
        get() = p.getBoolean("auswahlGanz", false)
        set(v) = p.edit().putBoolean("auswahlGanz", v).apply()

    /** Ring bei Stopp: 0 = aus, 1 = eigene Farbe, 2 = zufällige Effekte. */
    var buzzerPausenModus: Int
        get() = p.getInt("pausenModus", if (p.getBoolean("effekte", true)) 2 else 0)
        set(v) = p.edit().putInt("pausenModus", v).apply()

    /** Farbe für den Ring bei Stopp (wenn [buzzerPausenModus] = 1). */
    var buzzerPausenFarbe: Int
        get() = p.getInt("pausenFarbe", Farben.auswahl[7])
        set(v) = p.edit().putInt("pausenFarbe", v).apply()

    /** Nach so vielen Minuten Stopp geht der Ring aus (0 = immer an). */
    var buzzerEffektMinuten: Int
        get() = p.getInt("effektMin", 60)
        set(v) = p.edit().putInt("effektMin", v).apply()

    /** Soll-Arbeitszeit pro Arbeitstag (Mo–Fr) in Minuten. */
    var zielMinuten: Int
        get() = p.getInt("zielMin", -1).takeIf { it > 0 } ?: Math.round(p.getFloat("ziel", 7.7f) * 60)
        set(v) = p.edit().putInt("zielMin", v).apply()

    val tagesziel: Float get() = zielMinuten / 60f

    /** Letzte bekannte IP des Buzzers im WLAN (kommt per Bluetooth oder über die Suche im Netz). */
    var buzzerIp: String?
        get() = p.getString("buzzerIp", null)
        set(v) = p.edit().putString("buzzerIp", v).apply()

    /** Zugangs-Token für die WLAN-Schnittstelle des Buzzers (wird einmal erzeugt). */
    val buzzerToken: String
        get() = p.getString("buzzerToken", null)
            ?: java.util.UUID.randomUUID().toString().replace("-", "").take(24)
                .also { p.edit().putString("buzzerToken", it).apply() }

    /** Paket der Mail-App für „Per Mail an …“ (null = jedes Mal fragen). */
    var mailApp: String?
        get() = p.getString("mailApp", null)
        set(v) = p.edit().putString("mailApp", v).apply()

    /** Empfänger für „Per Mail an …“ im Wochenbericht. */
    var berichtMail: String?
        get() = p.getString("berichtMail", null)
        set(v) = p.edit().putString("berichtMail", v).apply()

    // ---------------------------------------------------------------- Zeitbuzzer
    var buzzerAdresse: String?
        get() = p.getString("buzzerAdresse", null)
        set(v) = p.edit().putString("buzzerAdresse", v).apply()

    var buzzerHelligkeit: Int
        get() = p.getInt("buzzerHell", 120)
        set(v) = p.edit().putInt("buzzerHell", v).apply()

    /** LED, bei der Projekt 1 am Ring beginnt (0–23). */
    var buzzerStartLed: Int
        get() = p.getInt("buzzerStart", 0)
        set(v) = p.edit().putInt("buzzerStart", v).apply()

    var buzzerRingUmgekehrt: Boolean
        get() = p.getBoolean("buzzerRingUm", false)
        set(v) = p.edit().putBoolean("buzzerRingUm", v).apply()

    var buzzerDrehUmgekehrt: Boolean
        get() = p.getBoolean("buzzerDrehUm", false)
        set(v) = p.edit().putBoolean("buzzerDrehUm", v).apply()

    /** Bei jeder Buchung (Projekt, Pause, Beendet) eine Benachrichtigung, auch am Sperrbildschirm. */
    var buchungMelden: Boolean
        get() = p.getBoolean("buchungMelden", true)
        set(v) = p.edit().putBoolean("buchungMelden", v).apply()

    /** Buzzer auch per Bluetooth suchen/verbinden (aus = nur WLAN). */
    var buzzerBluetooth: Boolean
        get() = p.getBoolean("buzzerBt", true)
        set(v) = p.edit().putBoolean("buzzerBt", v).apply()

    /** Für Drehgeber, die pro Raste nur zwei statt vier Signalwechsel liefern. */
    var buzzerHalbeRasten: Boolean
        get() = p.getBoolean("buzzerHalb", false)
        set(v) = p.edit().putBoolean("buzzerHalb", v).apply()
}

class Datenbank private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "zeitwuerfel.db", null, 1) {

    companion object {
        @Volatile private var instanz: Datenbank? = null
        fun von(context: Context) = instanz ?: synchronized(this) {
            instanz ?: Datenbank(context).also { instanz = it }
        }
    }

    /** Zählt hoch, sobald sich etwas ändert – die Oberfläche lädt dann neu. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE ereignis(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                zeit INTEGER NOT NULL,
                seite INTEGER NOT NULL,
                projekt TEXT NOT NULL,
                farbe INTEGER NOT NULL,
                pause INTEGER NOT NULL,
                UNIQUE(zeit, seite))"""
        )
        db.execSQL("CREATE INDEX idx_zeit ON ereignis(zeit)")
    }

    override fun onUpgrade(db: SQLiteDatabase, alt: Int, neu: Int) {}

    /** Neues Ereignis vom Buzzer. Gibt false zurück, wenn es schon da war. */
    fun einfuegen(zeit: Long, seite: Int, projekt: String, farbe: Int, pause: Boolean): Boolean {
        val cv = ContentValues().apply {
            put("zeit", zeit); put("seite", seite); put("projekt", projekt)
            put("farbe", farbe); put("pause", if (pause) 1 else 0)
        }
        val id = writableDatabase.insertWithOnConflict("ereignis", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        if (id != -1L) _version.value++
        return id != -1L
    }

    fun aendern(id: Long, projekt: String, farbe: Int, pause: Boolean, seite: Int) {
        val cv = ContentValues().apply {
            put("projekt", projekt); put("farbe", farbe); put("pause", if (pause) 1 else 0); put("seite", seite)
        }
        writableDatabase.update("ereignis", cv, "id=?", arrayOf(id.toString()))
        _version.value++
    }

    fun zeitAendern(id: Long, zeit: Long) {
        val cv = ContentValues().apply { put("zeit", zeit) }
        writableDatabase.updateWithOnConflict("ereignis", cv, "id=?", arrayOf(id.toString()), SQLiteDatabase.CONFLICT_IGNORE)
        _version.value++
    }

    fun loeschen(id: Long) {
        writableDatabase.delete("ereignis", "id=?", arrayOf(id.toString()))
        _version.value++
    }

    fun alleLoeschen() {
        writableDatabase.delete("ereignis", null, null)
        _version.value++
    }

    private fun lesen(where: String, args: Array<String>, order: String = "zeit ASC", limit: String? = null): List<Ereignis> {
        val liste = mutableListOf<Ereignis>()
        readableDatabase.query("ereignis", null, where, args, null, null, order, limit).use { c ->
            while (c.moveToNext()) {
                liste += Ereignis(
                    c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3), c.getInt(4), c.getInt(5) == 1
                )
            }
        }
        return liste
    }

    fun letztes(): Ereignis? = lesen("1=1", arrayOf(), "zeit DESC", "1").firstOrNull()

    /** Das zuletzt gelaufene echte Projekt (keine Pause), zum Weitermachen am Buzzer. */
    fun letztesProjekt(): Ereignis? = lesen("pause = 0", arrayOf(), "zeit DESC", "1").firstOrNull()

    /** Korrektur vom Buzzer: Der Abschnitt, der zur Zeit [zeit] lief, gehört zu einem anderen Projekt. */
    fun korrigieren(zeit: Long, seite: Int, projekt: String, farbe: Int, pause: Boolean) {
        val e = lesen("zeit <= ?", arrayOf(zeit.toString()), "zeit DESC", "1").firstOrNull() ?: return
        if (e.seite == seite && e.projekt == projekt && e.pause == pause) return
        try {
            aendern(e.id, projekt, farbe, pause, seite)
        } catch (_: android.database.sqlite.SQLiteConstraintException) {
            // gleiche Zeit + Seite gibt's schon – dann bleibt es, wie es ist
        }
    }

    /** Abschnitte, die den Zeitraum [von, bis) berühren, auf ihn zugeschnitten. Pausen sind nicht dabei. */
    fun abschnitte(von: Long, bis: Long, jetzt: Long = Instant.now().epochSecond): List<Abschnitt> {
        val davor = lesen("zeit < ?", arrayOf(von.toString()), "zeit DESC", "1")
        val drin = lesen("zeit >= ? AND zeit < ?", arrayOf(von.toString(), bis.toString()))
        val danach = lesen("zeit >= ?", arrayOf(bis.toString()), "zeit ASC", "1")
        val alle = davor + drin
        val ergebnis = mutableListOf<Abschnitt>()
        for ((i, e) in alle.withIndex()) {
            val naechstes = alle.getOrNull(i + 1) ?: danach.firstOrNull()
            val laeuft = naechstes == null
            val ende = naechstes?.zeit ?: jetzt
            val s = maxOf(e.zeit, von)
            val en = minOf(ende, bis)
            if (!e.pause && en > s) ergebnis += Abschnitt(e, s, en, laeuft && ende == jetzt)
        }
        return ergebnis
    }

    /** Alle Ereignisse eines Tages (für die Bearbeitung), inkl. Pausen. */
    fun ereignisseAm(tag: LocalDate): List<Ereignis> {
        val zone = ZoneId.systemDefault()
        val von = tag.atStartOfDay(zone).toEpochSecond()
        val bis = tag.plusDays(1).atStartOfDay(zone).toEpochSecond()
        return lesen("zeit >= ? AND zeit < ?", arrayOf(von.toString(), bis.toString()))
    }
}

fun tagesgrenzen(tag: LocalDate): Pair<Long, Long> {
    val zone = ZoneId.systemDefault()
    return tag.atStartOfDay(zone).toEpochSecond() to tag.plusDays(1).atStartOfDay(zone).toEpochSecond()
}

/** Plus/Minus gegenüber dem Soll, z. B. „+0:12 h“ oder „−1:05 h“. */
fun saldoText(sekunden: Long): String = (if (sekunden < 0) "−" else "+") + dauerText(kotlin.math.abs(sekunden))

/** Ist das ein Arbeitstag mit Soll (Mo–Fr)? */
fun arbeitstag(t: java.time.LocalDate) = t.dayOfWeek.value <= 5

fun dauerText(sekunden: Long): String {
    val m = sekunden / 60
    return "%d:%02d h".format(m / 60, m % 60)
}

/** Eine Zeile im Wochenbericht: ein Projekt mit Sekunden je Wochentag (Mo = 0) und der Summe. */
class Wochenzeile(val name: String, val farbe: Int, val proTag: LongArray) {
    val summe get() = proTag.sum()
}

/**
 * Wochenbericht: alle Abschnitte der Woche je Projekt zusammengefasst, aufgeteilt auf die Tage
 * (Abschnitte über Mitternacht werden geteilt). Größtes Projekt zuerst.
 */
fun wochenbericht(abschnitte: List<Abschnitt>, montag: LocalDate): List<Wochenzeile> {
    val grenzen = (0..6).map { tagesgrenzen(montag.plusDays(it.toLong())) }
    return abschnitte.groupBy { it.ereignis.projekt }.map { (name, liste) ->
        val proTag = LongArray(7)
        for (a in liste) for ((d, g) in grenzen.withIndex()) {
            proTag[d] += (minOf(a.ende, g.second) - maxOf(a.start, g.first)).coerceAtLeast(0)
        }
        Wochenzeile(name, liste.last().ereignis.farbe, proTag)
    }.sortedByDescending { it.summe }
}

/** Wochenbericht nach Gruppe geordnet (größte zuerst); ohne Gruppen eine Liste mit Gruppe „“. */
fun nachGruppen(bericht: List<Wochenzeile>): List<Pair<String, List<Wochenzeile>>> =
    bericht.groupBy { teileName(it.name).first }.toList().sortedByDescending { (_, l) -> l.sumOf { it.summe } }

/** Dauer ohne „h“, für Tabellen: 1:05 */
fun kurzDauer(sekunden: Long): String {
    val m = sekunden / 60
    return "%d:%02d".format(m / 60, m % 60)
}

/** Summen je Projekt, größtes zuerst. */
fun summen(abschnitte: List<Abschnitt>): List<Triple<String, Int, Long>> =
    abschnitte.groupBy { it.ereignis.projekt }
        .map { (name, l) -> Triple(name, l.last().ereignis.farbe, l.sumOf { it.dauer }) }
        .sortedByDescending { it.third }
