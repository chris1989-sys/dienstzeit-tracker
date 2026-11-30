package io.github.chris1989sys.dienstzeittracker.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.github.chris1989sys.dienstzeittracker.BuildConfig
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.core.Alarms
import io.github.chris1989sys.dienstzeittracker.core.Notifications
import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.databinding.ActivityMainBinding
import io.github.chris1989sys.dienstzeittracker.service.ShiftService
import io.github.chris1989sys.dienstzeittracker.shiftRepository
import io.github.chris1989sys.dienstzeittracker.update.UpdateChecker
import io.github.chris1989sys.dienstzeittracker.util.OemSettings
import io.github.chris1989sys.dienstzeittracker.util.SystemSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val repository by lazy { shiftRepository }

    private var loaded = false
    private var busy = false
    private var active: Shift? = null
    private var lastFinished: Shift? = null
    private var buttonShowsRunning: Boolean? = null

    private var availableUpdate: UpdateChecker.Release? = null
    private var downloadedApk: File? = null
    private var downloading = false

    // Erster Start: erst Benachrichtigungen, direkt danach die Akku-Optimierung, dann ggf. Hersteller-Hinweis.
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { askBatteryExemption() }
    private val batteryExemption =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { showManufacturerHint() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarPadding(binding.root)

        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_help) {
                startActivity(Intent(this, HelpActivity::class.java))
                true
            } else {
                false
            }
        }
        binding.shiftButton.setOnClickListener { onShiftButton() }
        binding.pannenMinus.setOnClickListener { changePannen(-1) }
        binding.pannenPlus.setOnClickListener { changePannen(+1) }
        binding.historyButton.setOnClickListener { startActivity(Intent(this, HistoryActivity::class.java)) }
        binding.updateCheckButton.setOnClickListener { checkForUpdate(manual = true) }
        binding.updateButton.setOnClickListener { onUpdateButton() }
        binding.versionText.text = getString(R.string.version_label, BuildConfig.VERSION_NAME)

        observeShift()

        if (savedInstanceState == null) {
            runFirstStartSetup()
            checkForUpdate(manual = false)
        }
    }

    // ---------------------------------------------------------------- Schicht

    private fun observeShift() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    repository.active.collect {
                        active = it
                        loaded = true
                        render()
                    }
                }
                launch {
                    repository.lastFinished.collect {
                        lastFinished = it
                        render()
                    }
                }
                launch {
                    // Beim Öffnen: laufende Schicht prüfen, Dienst und Wecker sicherstellen.
                    repository.tick()?.let {
                        Alarms.schedule(applicationContext, it.startMillis)
                        ShiftService.start(applicationContext)
                    }
                    var seconds = 0
                    while (true) {
                        delay(1_000)
                        render()
                        if (active != null && ++seconds % 10 == 0) repository.tick()
                    }
                }
            }
        }
    }

    private fun onShiftButton() {
        if (!loaded || busy) return
        busy = true
        render()
        lifecycleScope.launch {
            try {
                if (active == null) {
                    Notifications.cancelAutoEnded(this@MainActivity)
                    repository.startShift()
                    if (!Notifications.areEnabled(this@MainActivity)) showNotificationsOffHint()
                } else {
                    repository.endShift()?.let { showUndo(it) }
                }
            } finally {
                busy = false
                render()
            }
        }
    }

    private fun changePannen(delta: Int) {
        lifecycleScope.launch { repository.changePannen(delta) }
    }

    private fun showUndo(ended: Shift) {
        val duration = ShiftMath.formatDuration((ended.endMillis ?: ended.startMillis) - ended.startMillis)
        Snackbar.make(binding.root, getString(R.string.snack_ended, duration), 8_000)
            .setAction(R.string.undo) { lifecycleScope.launch { repository.undoEnd(ended.id) } }
            .show()
    }

    private fun showNotificationsOffHint() {
        Snackbar.make(binding.root, R.string.snack_notifications_off, 8_000)
            .setAction(R.string.snack_notifications_action) { SystemSettings.openNotificationSettings(this) }
            .show()
    }

    private fun render() {
        if (!loaded) return
        binding.shiftButton.isEnabled = !busy
        val shift = active
        if (shift == null) renderIdle() else renderRunning(shift, System.currentTimeMillis())
    }

    private fun renderRunning(shift: Shift, now: Long) {
        val elapsed = ShiftMath.elapsedMs(shift.startMillis, now)
        val percent = ShiftMath.percent(elapsed)
        val overtime = ShiftMath.isOvertime(elapsed)

        binding.statusText.text = getString(R.string.status_running, ShiftFormat.time(shift.startMillis))
        binding.percentText.text = getString(R.string.percent_value, percent)
        binding.percentText.setTextColor(percentColor(overtime))
        binding.timeText.text = if (overtime) {
            getString(
                R.string.time_over,
                ShiftMath.formatDuration(elapsed),
                ShiftMath.formatDuration(elapsed - ShiftMath.TARGET_MS),
            )
        } else {
            getString(R.string.time_running, ShiftMath.formatDuration(elapsed))
        }
        binding.carProgress.setProgress(ShiftMath.barFraction(elapsed), overtime)
        binding.carProgress.contentDescription = getString(R.string.progress_description, percent)
        binding.infoText.text = getString(
            R.string.info_running,
            ShiftFormat.time(shift.startMillis + ShiftMath.TARGET_MS),
            ShiftFormat.time(shift.startMillis + ShiftMath.AUTO_END_MS),
        )
        styleShiftButton(running = true)

        binding.pannenCount.text = shift.pannen.toString()
        binding.pannenMinus.isEnabled = shift.pannen > 0
        binding.pannenPlus.isEnabled = true
        binding.pannenHint.setText(R.string.pannen_hint_running)
    }

    private fun renderIdle() {
        val last = lastFinished
        binding.statusText.setText(R.string.status_idle)
        binding.percentText.text = getString(R.string.percent_value, 0)
        binding.percentText.setTextColor(percentColor(overtime = false))
        binding.timeText.text = if (last?.endMillis != null) {
            getString(
                R.string.time_idle_last,
                ShiftFormat.shortDate(last.startMillis),
                ShiftMath.formatDuration(last.endMillis - last.startMillis),
            )
        } else {
            ""
        }
        binding.carProgress.setProgress(0f, overtime = false)
        binding.carProgress.contentDescription = getString(R.string.progress_description, 0)
        binding.infoText.setText(R.string.info_idle)
        styleShiftButton(running = false)

        // Der Zähler zeigt bis zum nächsten Dienstbeginn den Stand der letzten Schicht.
        binding.pannenCount.text = (last?.pannen ?: 0).toString()
        binding.pannenMinus.isEnabled = false
        binding.pannenPlus.isEnabled = false
        binding.pannenHint.setText(R.string.pannen_hint_idle)
    }

    private fun percentColor(overtime: Boolean): Int = if (overtime) {
        ContextCompat.getColor(this, R.color.progress_over)
    } else {
        MaterialColors.getColor(binding.percentText, com.google.android.material.R.attr.colorOnSurface)
    }

    private fun styleShiftButton(running: Boolean) {
        if (buttonShowsRunning == running) return
        buttonShowsRunning = running
        val background = if (running) R.color.stop_red else R.color.brand_yellow
        val text = if (running) R.color.on_stop_red else R.color.brand_ink
        binding.shiftButton.setText(if (running) R.string.shift_end else R.string.shift_start)
        binding.shiftButton.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, background))
        binding.shiftButton.setTextColor(ContextCompat.getColor(this, text))
    }

    // ------------------------------------------------------------ Erster Start

    private fun runFirstStartSetup() {
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SETUP_DONE, false)) return
        prefs.edit().putBoolean(KEY_SETUP_DONE, true).apply()

        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            askBatteryExemption()
        }
    }

    private fun askBatteryExemption() {
        if (SystemSettings.isIgnoringBatteryOptimizations(this)) {
            showManufacturerHint()
            return
        }
        try {
            batteryExemption.launch(SystemSettings.batteryExemptionIntent(this))
        } catch (e: Exception) {
            showManufacturerHint()
        }
    }

    private fun showManufacturerHint() {
        val maker = OemSettings.maker() ?: return
        if (isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.setup_oem_title, maker.label))
            .setMessage(R.string.setup_oem_text)
            .setPositiveButton(R.string.setup_oem_open) { _, _ ->
                if (!OemSettings.open(this)) SystemSettings.openAppDetails(this)
            }
            .setNegativeButton(R.string.setup_later, null)
            .show()
    }

    // ------------------------------------------------------------------ Update

    private fun checkForUpdate(manual: Boolean) {
        if (manual) {
            binding.updateCheckButton.isEnabled = false
            binding.updateCheckButton.setText(R.string.update_checking)
        }
        lifecycleScope.launch {
            var failed = false
            val release = try {
                UpdateChecker.fetchLatest()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                null
            }
            binding.updateCheckButton.isEnabled = true
            binding.updateCheckButton.setText(R.string.update_check)
            when {
                release != null && UpdateChecker.isNewer(release.version, BuildConfig.VERSION_NAME) -> showUpdate(release)
                !manual -> Unit
                failed -> snack(getString(R.string.update_check_failed))
                else -> snack(getString(R.string.update_none, BuildConfig.VERSION_NAME))
            }
        }
    }

    private fun showUpdate(release: UpdateChecker.Release) {
        if (availableUpdate?.version != release.version) downloadedApk = null
        availableUpdate = release
        binding.updateCard.isVisible = true
        binding.updateTitle.text = getString(R.string.update_available, release.version)
        if (!downloading && downloadedApk == null) {
            binding.updateStatus.isVisible = false
            binding.updateProgress.isVisible = false
            binding.updateButton.setText(R.string.update_install)
        }
    }

    private fun onUpdateButton() {
        val release = availableUpdate ?: return
        downloadedApk?.takeIf { it.isFile }?.let {
            openInstaller(it)
            return
        }
        if (downloading) return
        downloading = true
        binding.updateButton.isEnabled = false
        binding.updateProgress.setProgressCompat(0, false)
        binding.updateProgress.isVisible = true
        binding.updateStatus.isVisible = true
        binding.updateStatus.text = getString(R.string.update_downloading, 0)

        lifecycleScope.launch {
            try {
                val apk = UpdateChecker.download(applicationContext, release) { percent ->
                    binding.updateProgress.setProgressCompat(percent, true)
                    binding.updateStatus.text = getString(R.string.update_downloading, percent)
                }
                downloadedApk = apk
                binding.updateButton.setText(R.string.update_install_again)
                openInstaller(apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                binding.updateStatus.setText(R.string.update_download_failed)
            } finally {
                downloading = false
                binding.updateButton.isEnabled = true
                binding.updateProgress.isVisible = false
            }
        }
    }

    private fun openInstaller(apk: File) {
        try {
            UpdateChecker.install(this, apk)
            binding.updateStatus.isVisible = true
            binding.updateStatus.setText(R.string.update_ready)
        } catch (e: Exception) {
            binding.updateStatus.isVisible = true
            binding.updateStatus.setText(R.string.update_install_failed)
        }
    }

    private fun snack(text: String) {
        Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG).show()
    }

    private companion object {
        const val KEY_SETUP_DONE = "setup_done"
    }
}
