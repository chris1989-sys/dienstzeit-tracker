package io.github.chris1989sys.dienstzeittracker.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.github.chris1989sys.dienstzeittracker.core.AutoStartPrefs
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
 * sie ins Konto. Dazu der automatische Dienstbeginn per Bluetooth (gilt nur auf diesem Handy).
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val pannenBoxes = LinkedHashMap<String, MaterialCheckBox>()
    private var updating = false

    /** Erlaubnis "Geräte in der Nähe" (ab Android 12) – danach gleich die Geräteliste. */
    private val bluetoothPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) chooseDevice() else Snackbar.make(binding.root, R.string.autostart_denied, Snackbar.LENGTH_LONG).show()
    }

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
        binding.autoStartButton.setOnClickListener { chooseDevice() }
        renderAutoStart()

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

    private fun renderAutoStart() {
        val prefs = AutoStartPrefs(this)
        binding.autoStartState.text = if (prefs.address == null) {
            getString(R.string.settings_autostart_off)
        } else {
            getString(R.string.settings_autostart_on, prefs.name ?: prefs.address)
        }
    }

    /** Gekoppelte Bluetooth-Geräte zur Auswahl, dazu "Aus". */
    @SuppressLint("MissingPermission") // geprüft: ohne Erlaubnis wird sie erst angefragt
    private fun chooseDevice() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
            return
        }
        val devices = try {
            getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
                .map { (it.name ?: it.address) to it.address }
                .sortedBy { it.first.lowercase() }
        } catch (e: SecurityException) {
            emptyList()
        }
        val prefs = AutoStartPrefs(this)
        val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.autostart_dialog_title)
        if (devices.isEmpty()) {
            dialog.setMessage(R.string.autostart_none).setPositiveButton(R.string.ok, null)
            if (prefs.address != null) {
                dialog.setNegativeButton(R.string.settings_autostart_off) { _, _ -> prefs.clear(); renderAutoStart() }
            }
        } else {
            val labels = listOf(getString(R.string.settings_autostart_off)) + devices.map { it.first }
            val selected = devices.indexOfFirst { it.second.equals(prefs.address, ignoreCase = true) } + 1
            dialog.setSingleChoiceItems(labels.toTypedArray(), selected) { d, which ->
                if (which == 0) prefs.clear() else prefs.set(devices[which - 1].second, devices[which - 1].first)
                renderAutoStart()
                d.dismiss()
            }
        }
        dialog.show()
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
