package io.github.chris1989sys.dienstzeittracker.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.chris1989sys.dienstzeittracker.App
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.core.Area
import io.github.chris1989sys.dienstzeittracker.core.CategoryPrefs
import io.github.chris1989sys.dienstzeittracker.core.CategorySettings
import io.github.chris1989sys.dienstzeittracker.core.Tally
import io.github.chris1989sys.dienstzeittracker.core.TallyMath
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.databinding.ActivityCountsBinding
import io.github.chris1989sys.dienstzeittracker.databinding.ItemCountBinding
import io.github.chris1989sys.dienstzeittracker.shiftRepository
import kotlinx.coroutines.launch

/**
 * Aufschlüsselung eines Bereichs (Pannen oder Mitgliedschaften) nach Unterkategorien.
 * Ohne [EXTRA_SHIFT_ID]: der laufende Dienst – mit einem Zähler (− / +) je Unterkategorie; läuft
 * keiner, der letzte Dienst zum Ansehen. Mit [EXTRA_SHIFT_ID]: eine Schicht der Historie, nur lesend.
 */
class CountsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCountsBinding
    private lateinit var area: Area
    private var shiftId = TODAY

    private var running: Shift? = null
    private var last: Shift? = null
    private var specific: Shift? = null
    private var settings = CategorySettings()
    private var shownKey: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityCountsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarPadding(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        area = Area.of(intent.getStringExtra(EXTRA_AREA))?.takeIf { it == Area.PANNEN || it == Area.MITGLIEDER } ?: Area.PANNEN
        shiftId = intent.getLongExtra(EXTRA_SHIFT_ID, TODAY)
        binding.toolbar.setTitle(
            when {
                shiftId != TODAY -> if (area == Area.PANNEN) R.string.area_pannen else R.string.area_mitglieder
                area == Area.PANNEN -> R.string.pannen_title
                else -> R.string.mitglieder_title
            }
        )
        binding.settingsButton.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        // In der Historie wird nur angesehen – Unterkategorien wählt man dort nicht.
        binding.settingsButton.isVisible = shiftId == TODAY

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    CategoryPrefs.flow(this@CountsActivity).collect {
                        settings = it
                        render()
                    }
                }
                if (shiftId == TODAY) {
                    launch {
                        shiftRepository.active.collect {
                            running = it
                            render()
                        }
                    }
                    launch {
                        shiftRepository.lastFinished.collect {
                            last = it
                            render()
                        }
                    }
                } else {
                    launch {
                        (application as App).database.shiftDao().observeById(shiftId).collect {
                            specific = it
                            render()
                        }
                    }
                }
            }
        }
    }

    private fun span(shift: Shift): String = getString(
        R.string.counts_span,
        ShiftFormat.date(shift.startMillis),
        ShiftFormat.time(shift.startMillis),
        ShiftFormat.time(shift.endMillis ?: shift.startMillis),
    )

    private fun render() {
        val source: Shift?
        val editable: Boolean
        val whenText: String
        val current = running
        val previous = last
        when {
            shiftId != TODAY -> {
                source = specific?.takeIf { it.endMillis != null }
                editable = false
                whenText = source?.let { span(it) } ?: getString(R.string.counts_gone)
            }
            current != null -> {
                source = current
                editable = true
                whenText = getString(R.string.counts_running, ShiftFormat.time(current.startMillis))
            }
            previous != null -> {
                source = previous
                editable = false
                whenText = getString(R.string.counts_last, span(previous))
            }
            else -> {
                source = null
                editable = false
                whenText = getString(R.string.counts_none)
            }
        }
        binding.whenText.text = whenText
        val tally = source?.tally() ?: Tally()
        val name = getString(if (area == Area.PANNEN) R.string.area_pannen else R.string.area_mitglieder)
        binding.totalLabel.text = getString(R.string.counts_total, name)
        binding.totalText.text = tally.total(area).toString()
        binding.noteText.text = when {
            editable && area == Area.PANNEN -> getString(R.string.counts_note_pannen)
            editable -> getString(R.string.counts_note_mitglieder)
            shiftId == TODAY -> getString(R.string.counts_note_idle)
            else -> ""
        }
        binding.noteText.isVisible = binding.noteText.text.isNotEmpty()

        val rows = if (source != null) TallyMath.rows(tally, settings, area) else emptyList()
        val key = listOf(rows, editable, tally)
        if (key == shownKey) return
        shownKey = key
        binding.rows.removeAllViews()
        for (row in rows) binding.rows.addView(rowView(row, editable, tally))
    }

    private fun rowView(row: TallyMath.Row, editable: Boolean, tally: Tally): android.view.View {
        val item = ItemCountBinding.inflate(layoutInflater, binding.rows, false)
        val label = when (row.kind) {
            TallyMath.Row.Kind.ART -> CategoryLabels.of(this, row.key ?: "")
            TallyMath.Row.Kind.OHNE -> getString(R.string.counts_ohne)
            TallyMath.Row.Kind.SEPA -> getString(R.string.counts_sepa)
        }
        item.labelText.text = label
        val note = if (row.off && row.kind != TallyMath.Row.Kind.SEPA) getString(R.string.counts_off_note) else null
        item.noteText.text = note
        item.noteText.isVisible = note != null
        if (row.off && row.kind != TallyMath.Row.Kind.SEPA) item.labelText.alpha = 0.7f
        item.valueText.text = row.value.toString()
        val counter = if (row.kind == TallyMath.Row.Kind.SEPA) Area.SEPA else area
        item.minusButton.isVisible = editable
        item.plusButton.isVisible = editable
        if (editable) {
            item.minusButton.contentDescription = getString(R.string.counts_minus, label)
            item.plusButton.contentDescription = getString(R.string.counts_plus, label)
            item.minusButton.isEnabled = row.value > 0
            item.plusButton.isEnabled = tally.total(counter) < TallyMath.COUNT_MAX
            item.minusButton.setOnClickListener { change(counter, row.key, -1) }
            item.plusButton.setOnClickListener { change(counter, row.key, +1) }
        }
        return item.root
    }

    private fun change(counter: Area, key: String?, delta: Int) {
        lifecycleScope.launch { shiftRepository.changeCount(counter, key, delta) }
    }

    companion object {
        const val EXTRA_AREA = "bereich"
        const val EXTRA_SHIFT_ID = "schicht"
        private const val TODAY = -1L

        /** Aufschlüsselung des laufenden Dienstes ([shiftId] = null) oder einer Schicht der Historie. */
        fun intent(context: Context, area: Area, shiftId: Long? = null): Intent =
            Intent(context, CountsActivity::class.java)
                .putExtra(EXTRA_AREA, area.key)
                .putExtra(EXTRA_SHIFT_ID, shiftId ?: TODAY)
    }
}

/** Anzeigenamen der Unterkategorien (Schlüssel siehe core/Categories). */
object CategoryLabels {
    fun of(context: Context, key: String): String {
        val res = when (key) {
            "weiterfahrt" -> R.string.cat_weiterfahrt
            "weiterfahrtBeschraenkt" -> R.string.cat_weiterfahrtBeschraenkt
            "keineAktion" -> R.string.cat_keineAktion
            "selbstGeschleppt" -> R.string.cat_selbstGeschleppt
            "fehlfahrt" -> R.string.cat_fehlfahrt
            "abschleppenPhz" -> R.string.cat_abschleppenPhz
            "blSchutzbrief" -> R.string.cat_blSchutzbrief
            "kind" -> R.string.cat_kind
            "basisEinzel" -> R.string.cat_basisEinzel
            "basisPartner" -> R.string.cat_basisPartner
            "plusEinzel" -> R.string.cat_plusEinzel
            "plusPartner" -> R.string.cat_plusPartner
            "premiumEinzel" -> R.string.cat_premiumEinzel
            "premiumPartner" -> R.string.cat_premiumPartner
            "upgradePlus" -> R.string.cat_upgradePlus
            "upgradePremium" -> R.string.cat_upgradePremium
            else -> return key
        }
        return context.getString(res)
    }
}
