package io.github.chris1989sys.dienstzeittracker.ui

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Hält den Inhalt aus Statusleiste, Navigationsleiste und Kamera-Aussparung heraus.
 * Mit [withKeyboard] weicht er zusätzlich der Bildschirmtastatur aus (Seiten mit Eingabefeldern).
 */
fun applySystemBarPadding(root: View, withKeyboard: Boolean = false) {
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val keyboard = if (withKeyboard) insets.getInsets(WindowInsetsCompat.Type.ime()).bottom else 0
        view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard))
        WindowInsetsCompat.CONSUMED
    }
}

/** Datums- und Uhrzeit-Texte in deutscher Schreibweise. */
object ShiftFormat {

    private fun format(pattern: String, millis: Long): String =
        SimpleDateFormat(pattern, Locale.GERMANY).format(Date(millis))

    /** "06:00" */
    fun time(millis: Long): String = format("HH:mm", millis)

    /** "Mo., 30.11.2026" */
    fun date(millis: Long): String = format("EEE, dd.MM.yyyy", millis)

    /** "30.11." */
    fun shortDate(millis: Long): String = format("dd.MM.", millis)

    fun isSameDay(a: Long, b: Long): Boolean {
        val first = Calendar.getInstance().apply { timeInMillis = a }
        val second = Calendar.getInstance().apply { timeInMillis = b }
        return first.get(Calendar.YEAR) == second.get(Calendar.YEAR) &&
            first.get(Calendar.DAY_OF_YEAR) == second.get(Calendar.DAY_OF_YEAR)
    }
}
