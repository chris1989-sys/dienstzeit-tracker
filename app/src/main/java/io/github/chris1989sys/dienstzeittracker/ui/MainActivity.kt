package io.github.chris1989sys.dienstzeittracker.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.badge.BadgeDrawable
import com.google.android.material.badge.BadgeUtils
import com.google.android.material.badge.ExperimentalBadgeUtils
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.github.chris1989sys.dienstzeittracker.BuildConfig
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.backup.BackupPrefs
import io.github.chris1989sys.dienstzeittracker.backup.BackupSync
import io.github.chris1989sys.dienstzeittracker.core.Alarms
import io.github.chris1989sys.dienstzeittracker.core.Notifications
import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.databinding.ActivityMainBinding
import io.github.chris1989sys.dienstzeittracker.friends.Cloud
import io.github.chris1989sys.dienstzeittracker.friends.Friend
import io.github.chris1989sys.dienstzeittracker.friends.FriendNotifications
import io.github.chris1989sys.dienstzeittracker.friends.FriendsMath
import io.github.chris1989sys.dienstzeittracker.friends.FriendsPrefs
import io.github.chris1989sys.dienstzeittracker.friends.FriendsRepository
import io.github.chris1989sys.dienstzeittracker.friends.PresenceSync
import io.github.chris1989sys.dienstzeittracker.service.ShiftService
import io.github.chris1989sys.dienstzeittracker.shiftRepository
import io.github.chris1989sys.dienstzeittracker.update.UpdateChecker
import io.github.chris1989sys.dienstzeittracker.util.OemSettings
import io.github.chris1989sys.dienstzeittracker.util.SystemSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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

    // Freunde im Dienst (nur aktiv, wenn angemeldet und eingerichtet)
    private val friendsPrefs by lazy { FriendsPrefs(this) }
    private var friendsActive = false
    private var friendsList: List<Friend>? = null
    private var updatingFriendsSwitch = false
    private var backupNotice: AlertDialog? = null
    private var requestBadge: BadgeDrawable? = null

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
            when (item.itemId) {
                R.id.action_help -> {
                    startActivity(Intent(this, HelpActivity::class.java))
                    true
                }
                R.id.action_friends -> {
                    openFriends()
                    true
                }
                else -> false
            }
        }
        binding.shiftButton.setOnClickListener { onShiftButton() }
        binding.pannenMinus.setOnClickListener { changePannen(-1) }
        binding.pannenPlus.setOnClickListener { changePannen(+1) }
        binding.historyButton.setOnClickListener { startActivity(Intent(this, HistoryActivity::class.java)) }
        binding.updateCheckButton.setOnClickListener { checkForUpdate(manual = true) }
        binding.updateButton.setOnClickListener { onUpdateButton() }
        binding.versionText.text = getString(R.string.version_label, BuildConfig.VERSION_NAME)
        binding.friendsButton.setOnClickListener { openFriends() }
        binding.friendsVisibleSwitch.setOnCheckedChangeListener { _, checked ->
            if (!updatingFriendsSwitch) {
                friendsPrefs.visible = checked
                PresenceSync.request(this)
            }
        }

        observeShift()
        observeFriends()
        observeBackup()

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

    // ------------------------------------------------------- Sicherung im Konto

    /**
     * Wer auf diesem Handy angemeldet ist, ohne sich hier (seit es die Sicherung gibt) angemeldet
     * zu haben – also schon vor Version 1.5 oder nach dem Umzug auf ein neues Handy –, erfährt
     * einmal von der Sicherung. Bis zur Zustimmung wird nichts ins Konto übertragen.
     */
    private fun showBackupNotice() {
        if (isFinishing || isDestroyed || backupNotice?.isShowing == true) return
        backupNotice = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.backup_notice_title)
            .setMessage(R.string.backup_notice_text)
            .setPositiveButton(R.string.backup_notice_ok) { _, _ ->
                BackupPrefs(applicationContext).informed = true
                BackupSync.request(applicationContext, download = true)
            }
            .setNegativeButton(R.string.backup_notice_friends) { _, _ -> openFriends() }
            .show()
    }

    override fun onDestroy() {
        backupNotice?.dismiss()
        backupNotice = null
        super.onDestroy()
    }

    /**
     * Zeigt den Hinweis, solange etwas auf die Übertragung ins Konto wartet (Schicht, Status für
     * Freunde), und meldet, wenn Schichten aus dem Konto übernommen wurden. Ohne Anmeldung
     * passiert hier nichts.
     */
    private fun observeBackup() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    try {
                        BackupSync.pending(applicationContext).collectLatest { pending ->
                            // Bei gutem Netz ist die Übertragung erledigt, bevor der Hinweis erscheint.
                            if (pending) delay(SYNC_HINT_DELAY_MS)
                            binding.syncHint.isVisible = pending
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("MainActivity", "Stand der Sicherung konnte nicht gelesen werden", e)
                    }
                }
                launch {
                    BackupSync.restored.collect { count ->
                        if (count > 0) {
                            snack(resources.getQuantityString(R.plurals.backup_restored, count, count))
                            BackupSync.restoredShown()
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------- Freunde im Dienst

    private fun openFriends() = startActivity(Intent(this, FriendsActivity::class.java))

    /**
     * Karte "Freunde im Dienst". Ohne Anmeldung zeigt sie nur den Hinweis und den Knopf – dann
     * wird auch keine Verbindung aufgebaut. Mit eingerichtetem Konto: Schalter "Für Freunde
     * sichtbar" und wer gerade im Dienst ist (Verbindung nur, solange die Seite zu sehen ist).
     */
    private fun observeFriends() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    Cloud.authState().collectLatest { uid ->
                        friendsList = null
                        friendsActive = uid != null && friendsPrefs.registered
                        showRequestCount(0)
                        renderFriends()
                        if (uid == null) {
                            PresenceSync.dropStrayRegistration(applicationContext)
                            return@collectLatest
                        }
                        // Sicherung: nachholen, was offen ist, und gelegentlich aus dem Konto abholen –
                        // aber erst, wenn der Nutzer von der Sicherung weiß.
                        if (BackupPrefs(applicationContext).informed) {
                            BackupSync.request(applicationContext)
                        } else {
                            showBackupNotice()
                        }
                        Cloud.acquire()
                        try {
                            if (!friendsActive) {
                                // Angemeldet, aber auf diesem Handy nicht eingerichtet – etwa nach
                                // dem Zurückspielen einer Sicherung auf ein neues Handy. Gibt es
                                // das Konto schon, wird es übernommen; sonst bleibt es beim Hinweis.
                                if (!adoptExistingAccount(uid)) return@collectLatest
                                friendsActive = true
                                renderFriends()
                            }
                            // Beim Öffnen der App nachziehen, falls ein Abgleich offen geblieben ist.
                            PresenceSync.request(applicationContext)
                            coroutineScope {
                                launch {
                                    FriendsRepository().observeFriends(uid).collect {
                                        friendsList = it
                                        renderFriends()
                                    }
                                }
                                launch { observeRequests(uid) }
                                // Ein Dienst läuft irgendwann ab, auch ohne neue Daten.
                                while (true) {
                                    delay(30_000)
                                    renderFriends()
                                }
                            }
                        } finally {
                            Cloud.release()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Die Freunde-Karte darf die Startseite nie stören.
                    Log.w("MainActivity", "Freunde konnten nicht geladen werden", e)
                }
            }
        }
    }

    /**
     * Offene Freundschaftsanfragen an mich: Ihre Zahl steht rot am Freunde-Symbol oben rechts.
     * Die Anfragen hängen am eigenen Freundescode, deshalb wird zuerst das Konto beobachtet.
     */
    private suspend fun observeRequests(uid: String) {
        val friends = FriendsRepository()
        try {
            friends.observeAccount(uid)
                .map { account -> account.code.takeIf { account.complete } }
                .distinctUntilChanged()
                .collectLatest { code ->
                    if (code == null) {
                        showRequestCount(0)
                    } else {
                        friends.observeIncoming(code).collect { showRequestCount(it.size) }
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Die Zahl ist nur ein Hinweis – ohne sie funktioniert alles andere weiter.
            Log.w("MainActivity", "Freundschaftsanfragen konnten nicht geladen werden", e)
            showRequestCount(0)
        }
    }

    @androidx.annotation.OptIn(ExperimentalBadgeUtils::class)
    private fun showRequestCount(count: Int) {
        val badge = requestBadge ?: run {
            if (count <= 0) return
            BadgeDrawable.create(this).also {
                it.backgroundColor = ContextCompat.getColor(this, R.color.stop_red)
                it.badgeTextColor = ContextCompat.getColor(this, R.color.on_stop_red)
                it.setContentDescriptionQuantityStringsResource(R.plurals.friends_requests_badge)
                requestBadge = it
                // Hängt sich an das Symbol, sobald die Kopfzeile aufgebaut ist.
                BadgeUtils.attachBadgeDrawable(it, binding.toolbar, R.id.action_friends)
            }
        }
        if (count > 0) badge.number = count
        badge.isVisible = count > 0
    }

    /** Übernimmt ein schon bestehendes Konto auf dieses Handy. false = keines da oder kein Netz. */
    private suspend fun adoptExistingAccount(uid: String): Boolean = try {
        val account = FriendsRepository().loadAccount(uid)
        if (account.complete) {
            friendsPrefs.adopt(uid, visible = account.visible ?: true, notify = account.notify)
            FriendNotifications.createChannel(this)
        }
        account.complete
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("MainActivity", "Konto konnte nicht geladen werden", e)
        false
    }

    private fun renderFriends() {
        updatingFriendsSwitch = true
        binding.friendsVisibleSwitch.isVisible = friendsActive
        binding.friendsVisibleSwitch.isChecked = friendsPrefs.visible
        updatingFriendsSwitch = false
        binding.friendsButton.setText(if (friendsActive) R.string.friends_card_button else R.string.friends_card_button_setup)
        binding.friendsSummary.text = friendsSummary()
    }

    private fun friendsSummary(): String {
        if (!friendsActive) return getString(R.string.friends_card_intro)
        val list = friendsList ?: return getString(R.string.friends_summary_loading)
        if (list.isEmpty()) return getString(R.string.friends_summary_none)
        val now = System.currentTimeMillis()
        val names = FriendsMath.sortForDisplay(list, now, { it.since }, { it.name })
            .filter { FriendsMath.isOnDuty(it.since, now) }
            .map { it.name ?: getString(R.string.friends_unknown_name) }
        if (names.isEmpty()) return getString(R.string.friends_summary_nobody)
        val shown = names.take(3).joinToString(", ")
        val text = if (names.size > 3) getString(R.string.friends_summary_more, shown, names.size - 3) else shown
        return getString(R.string.friends_summary_on_duty, text)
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

        /** Erst nach dieser Zeit erscheint „Wird synchronisiert …“ (bei gutem Netz also gar nicht). */
        const val SYNC_HINT_DELAY_MS = 2_500L
    }
}
