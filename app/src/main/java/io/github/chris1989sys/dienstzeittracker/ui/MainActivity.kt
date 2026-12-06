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
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import io.github.chris1989sys.dienstzeittracker.BuildConfig
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.backup.BackupPrefs
import io.github.chris1989sys.dienstzeittracker.backup.BackupSync
import io.github.chris1989sys.dienstzeittracker.core.Alarms
import io.github.chris1989sys.dienstzeittracker.core.Area
import io.github.chris1989sys.dienstzeittracker.core.CategoryPrefs
import io.github.chris1989sys.dienstzeittracker.core.CategorySettings
import io.github.chris1989sys.dienstzeittracker.core.TallyMath
import io.github.chris1989sys.dienstzeittracker.core.Notifications
import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.databinding.ActivityMainBinding
import io.github.chris1989sys.dienstzeittracker.databinding.DialogStartBinding
import io.github.chris1989sys.dienstzeittracker.databinding.ItemStartChoiceBinding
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
    private var categorySettings = CategorySettings()
    private var startDialog: AlertDialog? = null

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
                R.id.action_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java))
                    true
                }
                else -> false
            }
        }
        binding.shiftButton.setOnClickListener { onShiftButton() }
        binding.pannenMinus.setOnClickListener { changePannen(-1) }
        binding.pannenPlus.setOnClickListener { changePannen(+1) }
        binding.batterienMinus.setOnClickListener { changeCount(Area.BATTERIEN, -1) }
        binding.batterienPlus.setOnClickListener { changeCount(Area.BATTERIEN, +1) }
        binding.mitgliederMinus.setOnClickListener { changeCount(Area.MITGLIEDER, -1) }
        binding.mitgliederPlus.setOnClickListener { changeCount(Area.MITGLIEDER, +1) }
        // Mit Unterkategorien öffnet ein Tipp auf die Karte die Aufschlüsselung.
        binding.pannenCard.setOnClickListener { openCounts(Area.PANNEN) }
        binding.mitgliederCard.setOnClickListener { openCounts(Area.MITGLIEDER) }
        binding.startEditButton.setOnClickListener { active?.let { showStartDialog(it.startMillis, initial = false) } }
        binding.historyButton.setOnClickListener { startActivity(Intent(this, HistoryActivity::class.java)) }
        binding.updateCheckButton.setOnClickListener { checkForUpdate(manual = true) }
        binding.updateButton.setOnClickListener { onUpdateButton() }
        binding.versionText.text = getString(R.string.version_label, BuildConfig.VERSION_NAME)
        binding.whatsNewButton.setOnClickListener { showWhatsNew() }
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
                    CategoryPrefs.flow(this@MainActivity).collect {
                        categorySettings = it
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
                    // Könnte der letzte Dienst noch laufen („Dienstende“ versehentlich getippt)? Dann zuerst fragen.
                    val previous = lastFinished?.takeIf { ShiftMath.canContinue(it.startMillis, it.autoEnded, System.currentTimeMillis()) }
                    // Der Dienst (und der Status für Freunde) gilt sofort – die Abfragen klären nur, wozu er
                    // gehört und ab wann er zählt.
                    val started = repository.startShift()
                    if (!Notifications.areEnabled(this@MainActivity)) showNotificationsOffHint()
                    started?.let { if (previous != null) showContinueDialog(previous, it) else showStartDialog(it.startMillis, initial = true) }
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

    private fun changeCount(area: Area, delta: Int) {
        lifecycleScope.launch { repository.changeCount(area, null, delta) }
    }

    private fun openCounts(area: Area) {
        if (categorySettings.detailMode(area)) startActivity(CountsActivity.intent(this, area))
    }

    // ------------------------------------------------------- Zum vorherigen Dienst?

    /**
     * Gehört der neue Dienstbeginn zum vorherigen Dienst? Gefragt nur, wenn der vorherige noch
     * laufen könnte (ShiftMath.canContinue). „Gehört dazu“ setzt ihn samt Zählern fort, „Neuer
     * Dienst“ führt zur Abfrage, ab wann der neue zählt.
     */
    /** „Was ist neu?“: die Punkte zur installierten Version (beim Bauen aus NEUES.md übernommen). */
    private fun showWhatsNew() {
        val points = BuildConfig.WHATS_NEW.lines().filter { it.isNotBlank() }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.whats_new_title, BuildConfig.VERSION_NAME))
            .setMessage(if (points.isEmpty()) getString(R.string.whats_new_empty) else points.joinToString("\n\n") { "•  $it" })
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun showContinueDialog(previous: Shift, started: Shift) {
        if (isFinishing || isDestroyed) return
        startDialog?.dismiss()
        val end = previous.endMillis ?: previous.startMillis
        val day = if (ShiftFormat.isSameDay(previous.startMillis, System.currentTimeMillis())) "" else ShiftFormat.date(previous.startMillis) + ", "
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.continue_title)
            .setMessage(getString(R.string.continue_text, day + getString(R.string.continue_span, ShiftFormat.time(previous.startMillis), ShiftFormat.time(end))))
            .setCancelable(false)
            .setPositiveButton(R.string.continue_yes) { _, _ -> continuePrevious(previous, started) }
            .setNegativeButton(R.string.continue_no) { _, _ -> showStartDialog(started.startMillis, initial = true) }
            .create()
        dialog.setOnDismissListener { if (startDialog === dialog) startDialog = null }
        startDialog = dialog
        dialog.show()
    }

    private fun continuePrevious(previous: Shift, started: Shift) {
        lifecycleScope.launch {
            if (repository.continuePrevious(started.id, previous.id)) {
                Snackbar.make(binding.root, getString(R.string.continue_done, ShiftFormat.time(previous.startMillis)), Snackbar.LENGTH_LONG).show()
            } else {
                showStartDialog(started.startMillis, initial = true)
            }
        }
    }

    // ------------------------------------------------------- Dienstbeginn korrigieren

    /**
     * Abfrage zum Dienstbeginn: Schnellauswahl (nächstgelegene volle Stunde, genau) und freie
     * Uhrzeit. [initial] = direkt nach dem Tipp auf „Dienstbeginn“ (der Dienst läuft da schon).
     */
    private fun showStartDialog(base: Long, initial: Boolean) {
        if (isFinishing || isDestroyed) return
        startDialog?.dismiss()
        val view = DialogStartBinding.inflate(layoutInflater)
        view.startText.setText(if (initial) R.string.start_dialog_text_initial else R.string.start_dialog_text)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.start_dialog_title)
            .setView(view.root)
            .setPositiveButton(R.string.start_keep, null)
            .create()
        val now = System.currentTimeMillis()
        val previousEnd = lastFinished?.endMillis
        for (choice in ShiftMath.startChoices(base)) {
            val kind = when (choice.kind) {
                ShiftMath.StartKind.HOUR -> R.string.start_choice_hour
                ShiftMath.StartKind.EXACT -> if (initial) R.string.start_choice_exact_initial else R.string.start_choice_exact
            }
            val button = ItemStartChoiceBinding.inflate(layoutInflater, view.startChoices, false).root
            button.text = getString(R.string.start_choice_time, ShiftFormat.time(choice.time)) + " · " + getString(kind)
            button.tag = choice.kind.name
            if (choice.kind != ShiftMath.StartKind.EXACT) {
                button.isEnabled = ShiftMath.checkStart(choice.time, now, previousEnd) == null
            }
            button.setOnClickListener { applyStart(choice.time, dialog, view) }
            view.startChoices.addView(button)
        }
        view.startOther.setOnClickListener { pickStartTime(base, dialog, view) }
        dialog.setOnDismissListener { if (startDialog === dialog) startDialog = null }
        startDialog = dialog
        dialog.show()
    }

    private fun applyStart(time: Long, dialog: AlertDialog, view: DialogStartBinding) {
        lifecycleScope.launch {
            val before = active?.startMillis
            val problem = repository.correctStart(time)
            if (problem != null) {
                view.startError.text = startProblemText(problem)
                view.startError.isVisible = true
                return@launch
            }
            dialog.dismiss()
            if (before != time) {
                Snackbar.make(binding.root, getString(R.string.start_done, ShiftFormat.time(time)), Snackbar.LENGTH_LONG).show()
            }
        }
    }

    /** Freie, minutengenaue Eingabe – für größere Abweichungen. */
    private fun pickStartTime(base: Long, dialog: AlertDialog, view: DialogStartBinding) {
        val calendar = java.util.Calendar.getInstance().apply { timeInMillis = base }
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_24H)
            .setHour(calendar.get(java.util.Calendar.HOUR_OF_DAY))
            .setMinute(calendar.get(java.util.Calendar.MINUTE))
            .setTitleText(R.string.start_picker_title)
            .setInputMode(MaterialTimePicker.INPUT_MODE_KEYBOARD)
            .build()
        picker.addOnPositiveButtonClickListener {
            applyStart(ShiftMath.resolveClock(picker.hour, picker.minute, System.currentTimeMillis()), dialog, view)
        }
        picker.show(supportFragmentManager, "dienstbeginn")
    }

    private fun startProblemText(problem: ShiftMath.StartProblem): String = when (problem) {
        ShiftMath.StartProblem.ZUKUNFT -> getString(R.string.start_problem_future)
        ShiftMath.StartProblem.ZU_FRUEH -> getString(R.string.start_problem_past)
        ShiftMath.StartProblem.UEBERSCHNEIDUNG -> getString(R.string.start_problem_overlap, ShiftFormat.time(lastFinished?.endMillis ?: 0L))
        ShiftMath.StartProblem.KEIN_DIENST -> getString(R.string.start_problem_none)
    }

    /**
     * Zähler-Karte eines Bereichs. Batterien und Mitgliedschaften nur mit Haken in den
     * Einstellungen. Ohne Unterkategorien: − und + wie bisher. Mit Unterkategorien: nur die Summe;
     * ein Tipp auf die Karte öffnet die Aufschlüsselung.
     */
    private fun renderCounter(
        area: Area,
        source: Shift?,
        running: Boolean,
        card: com.google.android.material.card.MaterialCardView,
        count: android.widget.TextView,
        minus: android.view.View,
        plus: android.view.View,
        hint: android.widget.TextView,
        title: Int,
    ) {
        card.isVisible = categorySettings.shown(area)
        val detail = categorySettings.detailMode(area)
        val value = source?.tally()?.total(area) ?: 0
        count.text = if (detail) "$value ›" else value.toString()
        minus.isVisible = !detail
        plus.isVisible = !detail
        minus.isEnabled = running && value > 0
        plus.isEnabled = running && value < TallyMath.COUNT_MAX
        card.isClickable = detail
        card.isFocusable = detail
        card.contentDescription = if (detail) getString(R.string.counter_open, getString(title), value) else null
        hint.setText(
            when {
                running && detail -> R.string.counter_hint_detail_running
                running -> R.string.pannen_hint_running
                detail -> R.string.counter_hint_detail_idle
                else -> R.string.pannen_hint_idle
            }
        )
    }

    private fun renderCounters(source: Shift?, running: Boolean) {
        renderCounter(
            Area.PANNEN, source, running, binding.pannenCard, binding.pannenCount,
            binding.pannenMinus, binding.pannenPlus, binding.pannenHint, R.string.pannen_title,
        )
        renderCounter(
            Area.BATTERIEN, source, running, binding.batterienCard, binding.batterienCount,
            binding.batterienMinus, binding.batterienPlus, binding.batterienHint, R.string.batterien_title,
        )
        renderCounter(
            Area.MITGLIEDER, source, running, binding.mitgliederCard, binding.mitgliederCount,
            binding.mitgliederMinus, binding.mitgliederPlus, binding.mitgliederHint, R.string.mitglieder_title,
        )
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

        // Aufgerundeter Beginn, der noch bevorsteht
        val ahead = shift.startMillis > now
        binding.statusText.text = getString(
            if (ahead) R.string.status_upcoming else R.string.status_running,
            ShiftFormat.time(shift.startMillis),
        )
        binding.startEditButton.isVisible = true
        binding.percentText.text = getString(R.string.percent_value, percent)
        binding.percentText.setTextColor(percentColor(overtime))
        binding.timeText.text = if (ahead) {
            val minutes = (shift.startMillis - now + ShiftMath.MINUTE_MS - 1) / ShiftMath.MINUTE_MS
            getString(R.string.time_upcoming, ShiftMath.formatDuration(minutes * ShiftMath.MINUTE_MS))
        } else if (overtime) {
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

        renderCounters(shift, running = true)
    }

    private fun renderIdle() {
        val last = lastFinished
        binding.statusText.setText(R.string.status_idle)
        binding.startEditButton.isVisible = false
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

        // Die Zähler zeigen bis zum nächsten Dienstbeginn den Stand der letzten Schicht.
        renderCounters(last, running = false)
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
        startDialog?.dismiss()
        startDialog = null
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
        // "Sichtbar" aus der Dauerbenachrichtigung: Schalter gleich mitziehen.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                FriendsPrefs.changes.collect { renderFriends() }
            }
        }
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
