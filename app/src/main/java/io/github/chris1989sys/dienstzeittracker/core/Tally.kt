package io.github.chris1989sys.dienstzeittracker.core

/**
 * Bereiche mit Zählern: Pannen und Mitgliedschaften (jeweils mit Gesamtzahl und frei wählbaren
 * Unterkategorien) sowie SEPA-Lastschriften – eine eigene Zahl, die NICHT zu den
 * Mitgliedschaften zählt.
 */
enum class Area(val key: String) {
    PANNEN("pannen"),
    MITGLIEDER("mitglieder"),
    SEPA("sepa");

    companion object {
        fun of(key: String?): Area? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Unterkategorien in Anzeige-Reihenfolge. Die Schlüssel stehen so auch in der Datenbank
 * (database.rules.json) und in der Web-App (web/src/tally.js) – nie umbenennen.
 */
object Categories {
    val PANNEN = listOf(
        "weiterfahrt", "weiterfahrtBeschraenkt", "keineAktion", "selbstGeschleppt",
        "fehlfahrt", "abschleppenPhz", "blSchutzbrief", "batterien",
    )
    val MITGLIEDER = listOf(
        "kind", "basisEinzel", "basisPartner", "plusEinzel", "plusPartner",
        "premiumEinzel", "premiumPartner", "upgradePlus", "upgradePremium",
    )

    fun of(area: Area): List<String> = when (area) {
        Area.PANNEN -> PANNEN
        Area.MITGLIEDER -> MITGLIEDER
        Area.SEPA -> emptyList()
    }
}

/**
 * Zählerstand einer Schicht. [pannen] und [mitglieder] sind die Gesamtzahlen; die Unterteilung
 * ist nie größer – der Rest wurde ohne Unterkategorie gezählt.
 */
data class Tally(
    val pannen: Int = 0,
    val pannenDetail: Map<String, Int> = emptyMap(),
    val mitglieder: Int = 0,
    val mitgliederDetail: Map<String, Int> = emptyMap(),
    val sepa: Int = 0,
) {
    fun total(area: Area): Int = when (area) {
        Area.PANNEN -> pannen
        Area.MITGLIEDER -> mitglieder
        Area.SEPA -> sepa
    }

    fun detail(area: Area): Map<String, Int> = when (area) {
        Area.PANNEN -> pannenDetail
        Area.MITGLIEDER -> mitgliederDetail
        Area.SEPA -> emptyMap()
    }
}

/** Welche Unterkategorien jemand zählt (Einstellungen). */
data class CategorySettings(
    val pannen: List<String> = emptyList(),
    val mitglieder: List<String> = emptyList(),
    val sepa: Boolean = false,
) {
    fun enabled(area: Area): List<String> = when (area) {
        Area.PANNEN -> pannen
        Area.MITGLIEDER -> mitglieder
        Area.SEPA -> emptyList()
    }

    /**
     * Wird in diesem Bereich nach Unterkategorien gezählt? Dann zeigt die Startseite nur die
     * Summe, und ein Tipp darauf öffnet die Aufschlüsselung. (Bei Mitgliedschaften zählt SEPA mit.)
     */
    fun detailMode(area: Area): Boolean = when (area) {
        Area.PANNEN -> pannen.isNotEmpty()
        Area.MITGLIEDER, Area.SEPA -> mitglieder.isNotEmpty() || sepa
    }

    companion object {
        /** Nur bekannte Unterkategorien, in fester Reihenfolge. */
        fun of(pannen: Collection<String>, mitglieder: Collection<String>, sepa: Boolean) = CategorySettings(
            Categories.PANNEN.filter { it in pannen },
            Categories.MITGLIEDER.filter { it in mitglieder },
            sepa,
        )
    }
}

/** Reine Zähl-Regeln – dieselben wie in der Web-App (web/src/tally.js). */
object TallyMath {

    const val COUNT_MAX = 999

    /** Eine Zeile der Aufschlüsselung. */
    data class Row(val kind: Kind, val key: String?, val value: Int, val off: Boolean) {
        enum class Kind { ART, OHNE, SEPA }
    }

    private fun cleanDetail(detail: Map<String, Int>, keys: List<String>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for (key in keys) {
            val value = detail[key] ?: continue
            if (value in 1..COUNT_MAX) out[key] = value
        }
        return out
    }

    /** Aufräumen: Unbekanntes fällt weg; ist eine Unterteilung größer als ihre Gesamtzahl, gilt sie. */
    fun normalize(t: Tally): Tally {
        val pannenDetail = cleanDetail(t.pannenDetail, Categories.PANNEN)
        val mitgliederDetail = cleanDetail(t.mitgliederDetail, Categories.MITGLIEDER)
        return Tally(
            pannen = maxOf(t.pannen.coerceIn(0, COUNT_MAX), pannenDetail.values.sum()).coerceAtMost(COUNT_MAX),
            pannenDetail = pannenDetail,
            mitglieder = maxOf(t.mitglieder.coerceIn(0, COUNT_MAX), mitgliederDetail.values.sum()).coerceAtMost(COUNT_MAX),
            mitgliederDetail = mitgliederDetail,
            sepa = t.sepa.coerceIn(0, COUNT_MAX),
        )
    }

    /** Wie viele der Gesamtzahl ohne Unterkategorie gezählt wurden. */
    fun uncategorized(t: Tally, area: Area): Int = t.total(area) - t.detail(area).values.sum()

    /**
     * Ändert einen Zähler um +1 oder −1 ([key] = Unterkategorie oder null für „ohne
     * Unterkategorie“). Liefert den neuen Stand oder null, wenn sich nichts ändert.
     *  - Unterkategorie +1 zählt auch in die Gesamtzahl, −1 nimmt dort wieder eins weg.
     *  - Ohne Unterkategorie −1 nimmt zuerst von dem, was ohne Unterkategorie gezählt wurde; ist da
     *    nichts mehr, von der letzten Unterkategorie, in der etwas steht – die Summe bleibt stimmig.
     */
    fun change(value: Tally, area: Area, key: String?, delta: Int): Tally? {
        val t = normalize(value)
        if (delta != 1 && delta != -1) return null
        if (area == Area.SEPA) {
            val next = (t.sepa + delta).coerceIn(0, COUNT_MAX)
            return if (next == t.sepa) null else t.copy(sepa = next)
        }
        val keys = Categories.of(area)
        val detail = LinkedHashMap(t.detail(area))
        var total = t.total(area)
        if (key != null) {
            if (key !in keys) return null
            if (delta > 0) {
                if (total >= COUNT_MAX) return null
                detail[key] = (detail[key] ?: 0) + 1
                total += 1
            } else {
                val current = detail[key] ?: 0
                if (current <= 0) return null
                if (current == 1) detail.remove(key) else detail[key] = current - 1
                total -= 1
            }
        } else if (delta > 0) {
            if (total >= COUNT_MAX) return null
            total += 1
        } else {
            if (total <= 0) return null
            if (total - detail.values.sum() <= 0) {
                val last = keys.lastOrNull { (detail[it] ?: 0) > 0 } ?: return null
                val current = detail.getValue(last)
                if (current == 1) detail.remove(last) else detail[last] = current - 1
            }
            total -= 1
        }
        val ordered = cleanDetail(detail, keys)
        return when (area) {
            Area.PANNEN -> t.copy(pannen = total, pannenDetail = ordered)
            Area.MITGLIEDER -> t.copy(mitglieder = total, mitgliederDetail = ordered)
            Area.SEPA -> t
        }
    }

    /**
     * Zeilen der Aufschlüsselung: eingeschaltete Unterkategorien (und ausgeschaltete, in denen
     * noch etwas steht), „Ohne Unterkategorie“ (wenn dort etwas steht – oder wenn sonst nichts zu
     * zählen wäre) und bei Mitgliedschaften SEPA.
     */
    fun rows(value: Tally, settings: CategorySettings, area: Area): List<Row> {
        val t = normalize(value)
        val on = settings.enabled(area).toSet()
        val rows = ArrayList<Row>()
        for (key in Categories.of(area)) {
            val count = t.detail(area)[key] ?: 0
            if (key in on || count > 0) rows += Row(Row.Kind.ART, key, count, off = key !in on)
        }
        val rest = uncategorized(t, area)
        if (rest > 0 || on.isEmpty()) rows += Row(Row.Kind.OHNE, null, rest, off = false)
        if (area == Area.MITGLIEDER && (settings.sepa || t.sepa > 0)) rows += Row(Row.Kind.SEPA, null, t.sepa, off = !settings.sepa)
        return rows
    }

    // ------------------------------------------------------------- Ablage in der Datenbank des Handys

    /** Unterteilung als Text für die Datenbank des Handys: "weiterfahrt:2,batterien:1" (leer = null). */
    fun encode(detail: Map<String, Int>): String? =
        detail.filterValues { it > 0 }.entries.joinToString(",") { "${it.key}:${it.value}" }.ifEmpty { null }

    fun decode(text: String?, keys: List<String>): Map<String, Int> {
        if (text.isNullOrBlank()) return emptyMap()
        val parsed = HashMap<String, Int>()
        for (part in text.split(',')) {
            val key = part.substringBefore(':', "")
            val value = part.substringAfter(':', "").toIntOrNull() ?: continue
            parsed[key] = value
        }
        return cleanDetail(parsed, keys)
    }
}
