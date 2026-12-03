package io.github.chris1989sys.dienstzeittracker.ui

import android.os.Bundle
import android.widget.LinearLayout
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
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
 * Einstellungen: welche Unterkategorien bei Pannen und Mitgliedschaften gezählt werden und ob
 * SEPA-Lastschriften gezählt werden. Jede Änderung gilt sofort; angemeldet wandert sie ins Konto.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val pannenBoxes = LinkedHashMap<String, MaterialCheckBox>()
    private val mitgliederBoxes = LinkedHashMap<String, MaterialCheckBox>()
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarPadding(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        addBoxes(binding.pannenChecks, Categories.PANNEN, pannenBoxes)
        addBoxes(binding.mitgliederChecks, Categories.MITGLIEDER, mitgliederBoxes)
        binding.sepaCheck.setOnCheckedChangeListener { _, _ -> save() }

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
        for ((key, box) in mitgliederBoxes) box.isChecked = key in settings.mitglieder
        binding.sepaCheck.isChecked = settings.sepa
        updating = false
    }

    private fun save() {
        if (updating) return
        val next = CategorySettings.of(
            pannenBoxes.filterValues { it.isChecked }.keys,
            mitgliederBoxes.filterValues { it.isChecked }.keys,
            binding.sepaCheck.isChecked,
        )
        if (CategoryPrefs(this).set(next)) BackupSync.request(this)
    }
}
