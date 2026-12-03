package io.github.chris1989sys.dienstzeittracker.ui

import android.os.Bundle
import android.widget.LinearLayout
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.checkbox.MaterialCheckBox
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.backup.BackupSync
import io.github.chris1989sys.dienstzeittracker.core.Categories
import io.github.chris1989sys.dienstzeittracker.core.CategoryPrefs
import io.github.chris1989sys.dienstzeittracker.core.CategorySettings
import io.github.chris1989sys.dienstzeittracker.databinding.ActivitySettingsBinding
import io.github.chris1989sys.dienstzeittracker.friends.Cloud
import kotlinx.coroutines.launch

/**
 * Einstellungen: welche Pannen-Unterkategorien gezählt werden, dazu je ein Haken für Batterien
 * und Mitgliedschaften – bei Mitgliedschaften danach die Wahl „nur Gesamtzahl“ oder „mit
 * Unterkategorien“ (alle auf einmal, dazu SEPA). Jede Änderung gilt sofort; angemeldet wandert
 * sie ins Konto.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val pannenBoxes = LinkedHashMap<String, MaterialCheckBox>()
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarPadding(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        addBoxes(binding.pannenChecks, Categories.PANNEN, pannenBoxes)
        binding.batterienCheck.setOnCheckedChangeListener { _, _ -> save() }
        binding.mitgliederCheck.setOnCheckedChangeListener { _, checked ->
            if (!updating && checked) {
                // Nach dem Haken: zuerst nur die Gesamtzahl
                updating = true
                binding.mitgliederArtGroup.check(R.id.mitgliederGesamtRadio)
                updating = false
            }
            save()
        }
        binding.mitgliederArtGroup.setOnCheckedChangeListener { _, _ -> save() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                binding.syncText.setText(if (Cloud.uid != null) R.string.settings_sync_on else R.string.settings_sync_off)
                CategoryPrefs.flow(this@SettingsActivity).collect { show(it) }
            }
        }
    }

    private fun addBoxes(container: LinearLayout, keys: List<String>, boxes: MutableMap<String, MaterialCheckBox>) {
        val minHeight = (48 * resources.displayMetrics.density).toInt()
        for (key in keys) {
            val box = MaterialCheckBox(this).apply {
                text = CategoryLabels.of(this@SettingsActivity, key)
                tag = key
                this.minHeight = minHeight
                setOnCheckedChangeListener { _, _ -> save() }
            }
            container.addView(box, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            boxes[key] = box
        }
    }

    private fun show(settings: CategorySettings) {
        updating = true
        for ((key, box) in pannenBoxes) box.isChecked = key in settings.pannen
        binding.batterienCheck.isChecked = settings.batterien
        binding.mitgliederCheck.isChecked = settings.mitglieder
        binding.mitgliederArtGroup.isVisible = settings.mitglieder
        binding.mitgliederArtGroup.check(if (settings.mitgliederArten) R.id.mitgliederArtenRadio else R.id.mitgliederGesamtRadio)
        updating = false
    }

    private fun save() {
        if (updating) return
        val mitglieder = binding.mitgliederCheck.isChecked
        binding.mitgliederArtGroup.isVisible = mitglieder
        val next = CategorySettings.of(
            pannen = pannenBoxes.filterValues { it.isChecked }.keys,
            batterien = binding.batterienCheck.isChecked,
            mitglieder = mitglieder,
            mitgliederArten = mitglieder && binding.mitgliederArtGroup.checkedRadioButtonId == R.id.mitgliederArtenRadio,
        )
        if (CategoryPrefs(this).set(next)) BackupSync.request(this)
    }
}
