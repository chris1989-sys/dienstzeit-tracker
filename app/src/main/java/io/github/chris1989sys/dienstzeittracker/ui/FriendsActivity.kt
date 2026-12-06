package io.github.chris1989sys.dienstzeittracker.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.backup.BackupSync
import io.github.chris1989sys.dienstzeittracker.core.Notifications
import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import io.github.chris1989sys.dienstzeittracker.databinding.ActivityFriendsBinding
import io.github.chris1989sys.dienstzeittracker.databinding.DialogNameBinding
import io.github.chris1989sys.dienstzeittracker.databinding.ItemFriendBinding
import io.github.chris1989sys.dienstzeittracker.databinding.ItemOutgoingBinding
import io.github.chris1989sys.dienstzeittracker.databinding.ItemRequestBinding
import io.github.chris1989sys.dienstzeittracker.friends.Account
import io.github.chris1989sys.dienstzeittracker.friends.Cloud
import io.github.chris1989sys.dienstzeittracker.friends.Friend
import io.github.chris1989sys.dienstzeittracker.friends.FriendNotifications
import io.github.chris1989sys.dienstzeittracker.friends.FriendsMath
import io.github.chris1989sys.dienstzeittracker.friends.FriendsPrefs
import io.github.chris1989sys.dienstzeittracker.friends.FriendsRepository
import io.github.chris1989sys.dienstzeittracker.friends.GoogleLogin
import io.github.chris1989sys.dienstzeittracker.friends.IncomingRequest
import io.github.chris1989sys.dienstzeittracker.friends.NotifyMode
import io.github.chris1989sys.dienstzeittracker.friends.PresenceSync
import io.github.chris1989sys.dienstzeittracker.friends.RequestRejectedException
import io.github.chris1989sys.dienstzeittracker.shiftRepository
import io.github.chris1989sys.dienstzeittracker.util.SystemSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Seite "Freunde im Dienst": Anmeldung, eigener Freundescode, Anfragen, Freundesliste mit
 * Status, Benachrichtigungs-Einstellung, Datenschutz-Hinweis, Abmelden und Konto löschen.
 *
 * Die Verbindung zur Datenbank besteht nur, solange die Seite zu sehen ist.
 */
class FriendsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFriendsBinding
    private val prefs by lazy { FriendsPrefs(this) }
    private val friendsRepository = FriendsRepository()

    // Stand, wie er von der Datenbank gemeldet wird
    private var uid: String? = null
    private var account: Account? = null
    private var friends: List<Friend>? = null
    private var incoming: List<IncomingRequest> = emptyList()
    private var connected = false
    private var slowConnect = false
    private var loadFailed = false
    private var activeShiftStart: Long? = null

    // Was gerade läuft
    private var loginBusy = false
    private var working = false
    private var leaving = false
    private var updatingViews = false

    // Was zuletzt in den Listen stand – neu aufgebaut wird nur, wenn sich etwas geändert hat.
    private var shownIncoming: Any? = null
    private var shownFriends: Any? = null
    private var shownOutgoing: Any? = null

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityFriendsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarPadding(binding.root, withKeyboard = true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.loginButton.setOnClickListener { GoogleLogin.signIn(this) }
        binding.retryButton.setOnClickListener { recreate() }
        binding.loadingSignOut.setOnClickListener { signOut() }

        binding.setupDone.setOnClickListener { finishSetup() }
        binding.setupSignOut.setOnClickListener { signOut() }
        binding.setupDelete.setOnClickListener { confirmDelete() }

        binding.codeText.setOnClickListener { copyCode() }
        binding.shareButton.setOnClickListener { shareCode() }
        binding.nameEdit.setOnClickListener { editName() }
        binding.visibleSwitch.setOnCheckedChangeListener { _, checked ->
            if (!updatingViews) {
                prefs.visible = checked
                PresenceSync.request(this)
                render()
            }
        }
        binding.addButton.setOnClickListener { sendRequest() }
        binding.addCode.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                sendRequest()
                true
            } else {
                false
            }
        }
        binding.notifyGroup.setOnCheckedChangeListener { _, checkedId ->
            if (!updatingViews) {
                val mode = modeFor(checkedId)
                prefs.notifyMode = mode
                PresenceSync.request(this)
                if (mode != NotifyMode.OFF) askNotificationPermission()
                render()
            }
        }
        binding.notifySettingsButton.setOnClickListener { SystemSettings.openNotificationSettings(this) }
        binding.signOutButton.setOnClickListener { confirmSignOut() }
        binding.deleteButton.setOnClickListener { confirmDelete() }

        observe()
    }

    override fun onResume() {
        super.onResume()
        // Zurück aus dem Browser, ohne dass die Anmeldung abgeschlossen wurde: kein Fehler.
        GoogleLogin.onReturned()
        // z. B. nach der Rückkehr aus den Benachrichtigungs-Einstellungen
        render()
    }

    // ------------------------------------------------------------------ Beobachten

    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    shiftRepository.active.collect {
                        activeShiftStart = it?.startMillis
                        render()
                    }
                }
                launch { PresenceSync.changes.collect { render() } }
                launch { FriendsPrefs.changes.collect { render() } }
                launch { GoogleLogin.state.collect { onLoginState(it) } }
                try {
                    Cloud.authState().collectLatest { current ->
                        uid = current
                        account = null
                        friends = null
                        incoming = emptyList()
                        connected = false
                        loadFailed = false
                        clearLists()
                        render()
                        if (current != null) {
                            // Sicherung: nach der Anmeldung die Schichten aus dem Konto holen.
                            BackupSync.request(applicationContext)
                            watch(current)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Anmeldestatus konnte nicht gelesen werden", e)
                }
            }
        }
    }

    /** Hält die Anzeige aktuell, solange die Seite sichtbar und jemand angemeldet ist. */
    private suspend fun watch(uid: String) {
        Cloud.acquire()
        slowConnect = false
        try {
            coroutineScope {
                val accounts = MutableStateFlow<Account?>(null)
                launch {
                    // Dauert der Verbindungsaufbau auffällig lange, einen Hinweis aufs Internet zeigen.
                    delay(CONNECT_HINT_MS)
                    slowConnect = true
                    render()
                }
                launch {
                    friendsRepository.observeConnected().collect {
                        connected = it
                        render()
                    }
                }
                launch {
                    friendsRepository.observeAccount(uid).collect {
                        accounts.value = it
                        onAccount(it)
                    }
                }
                // Anfragen und Freunde – erst, wenn das Konto eingerichtet ist.
                launch {
                    accounts.map { it?.takeIf(Account::complete)?.code }.distinctUntilChanged().collectLatest { code ->
                        if (code == null) return@collectLatest
                        coroutineScope {
                            launch {
                                friendsRepository.observeIncoming(code).collect {
                                    incoming = it
                                    render()
                                }
                            }
                            launch {
                                friendsRepository.observeFriends(uid).collect {
                                    friends = it
                                    render()
                                }
                            }
                            launch {
                                // Restzeit der Freunde im Dienst läuft weiter, und ein Dienst läuft
                                // irgendwann ab – beides auch ohne neue Daten.
                                while (true) {
                                    // Zur vollen Minute neu zeichnen: Dann springt die Restzeit pünktlich um.
                                    val untilMinute = ShiftMath.MINUTE_MS - System.currentTimeMillis() % ShiftMath.MINUTE_MS
                                    delay(minOf(REFRESH_MS, untilMinute + 250))
                                    render()
                                }
                            }
                        }
                    }
                }
                // Eigene Anfragen: Sobald eine beantwortet wurde, von der Merkliste streichen.
                launch {
                    accounts.map { it?.outgoing.orEmpty() }.distinctUntilChanged().collectLatest { codes ->
                        coroutineScope {
                            for (code in codes) {
                                launch {
                                    friendsRepository.observeRequestOpen(uid, code).collect { open ->
                                        if (!open) {
                                            try {
                                                friendsRepository.forgetOutgoing(uid, code)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                Log.w(TAG, "Merkliste konnte nicht aufgeräumt werden", e)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Daten konnten nicht geladen werden", e)
            if (Cloud.uid == uid && !leaving) {
                loadFailed = true
                account = null
                render()
            }
        } finally {
            Cloud.release()
        }
    }

    private fun onAccount(value: Account) {
        account = value
        if (leaving) return
        if (value.complete && !prefs.registered) {
            // Dieses Handy sieht das Konto zum ersten Mal: Einstellungen von dort übernehmen.
            prefs.adopt(value.uid, visible = value.visible ?: true, notify = value.notify)
            FriendNotifications.createChannel(this)
            PresenceSync.request(this)
        } else if (!value.complete && prefs.registered) {
            // Das Konto wurde auf einem anderen Gerät gelöscht.
            prefs.registered = false
        }
        render()
    }

    // ------------------------------------------------------------------ Anzeige

    private fun render() {
        if (!::binding.isInitialized) return
        val current = account
        val signedIn = uid != null
        val ready = signedIn && !leaving && current != null && current.complete
        val setup = signedIn && !leaving && current != null && !current.complete
        val loading = leaving || (signedIn && current == null)

        binding.signedOutGroup.isVisible = !signedIn && !leaving
        binding.loadingGroup.isVisible = loading
        binding.setupGroup.isVisible = setup
        binding.mainGroup.isVisible = ready

        if (!signedIn) {
            binding.loginButton.isEnabled = !loginBusy
            binding.loginProgress.isVisible = loginBusy
        }
        if (loading) {
            val failed = loadFailed && !leaving
            binding.loadingProgress.isVisible = !failed
            binding.loadingText.setText(
                when {
                    leaving -> R.string.friends_wait
                    failed -> R.string.friends_load_failed
                    connected -> R.string.friends_loading
                    slowConnect -> R.string.friends_connecting_slow
                    else -> R.string.friends_connecting
                }
            )
            binding.retryButton.isVisible = failed
            binding.loadingSignOut.isVisible = failed
        }
        if (setup) binding.setupDone.isEnabled = !working
        if (ready) renderMain(current)
    }

    private fun renderMain(current: Account) {
        val now = System.currentTimeMillis()
        binding.offlineText.isVisible = !connected
        binding.codeText.text = FriendsMath.formatCode(current.code.orEmpty())
        binding.nameText.text = getString(R.string.friends_name_label, current.name.orEmpty())

        updatingViews = true
        binding.visibleSwitch.isChecked = prefs.visible
        binding.notifyGroup.check(buttonFor(prefs.notifyMode))
        updatingViews = false

        binding.ownStatusText.text = ownStatus(now)
        binding.addButton.isEnabled = !working

        val blocked = prefs.notifyMode != NotifyMode.OFF && !Notifications.areEnabled(this)
        binding.notifyBlockedText.isVisible = blocked
        binding.notifySettingsButton.isVisible = blocked

        renderIncoming()
        renderFriends(now)
        renderOutgoing(current)
    }

    private fun ownStatus(now: Long): String {
        val start = activeShiftStart?.takeIf { FriendsMath.isOnDuty(it, now) }
        val visible = prefs.visible
        return when {
            start == null && visible -> getString(R.string.friends_own_idle_visible)
            start == null -> getString(R.string.friends_own_idle_hidden)
            !visible -> getString(R.string.friends_own_duty_hidden)
            PresenceSync.isPublished(this, start) -> getString(R.string.friends_own_duty_visible, ShiftFormat.time(start))
            else -> getString(R.string.friends_own_duty_pending)
        }
    }

    private fun renderIncoming() {
        binding.incomingTitle.isVisible = incoming.isNotEmpty()
        val key = incoming to working
        if (key == shownIncoming) return
        shownIncoming = key
        binding.incomingList.removeAllViews()
        for (request in incoming) {
            val row = ItemRequestBinding.inflate(layoutInflater, binding.incomingList, false)
            row.requestText.text = getString(R.string.friends_incoming_text, request.name)
            row.requestCode.text = getString(R.string.friends_incoming_code, FriendsMath.formatCode(request.code))
            row.acceptButton.isEnabled = !working
            row.declineButton.isEnabled = !working
            row.acceptButton.setOnClickListener {
                val current = account ?: return@setOnClickListener
                write {
                    friendsRepository.accept(current, request)
                    snack(getString(R.string.friends_accepted, request.name))
                }
            }
            row.declineButton.setOnClickListener {
                val current = account ?: return@setOnClickListener
                write { friendsRepository.decline(current, request) }
            }
            binding.incomingList.addView(row.root)
        }
    }

    private fun renderFriends(now: Long) {
        val list = friends
        binding.friendsEmpty.isVisible = list != null && list.isEmpty()
        val sorted = FriendsMath.sortForDisplay(list.orEmpty(), now, { it.since }, { it.name })
        val rows = sorted.map { friend ->
            val since = friend.since?.takeIf { FriendsMath.isOnDuty(it, now) }
            Triple(friend, since, since?.let { outlookText(it, now) })
        }
        // Der Ausblick gehört zum Schlüssel: So wird die Liste jede Minute neu aufgebaut.
        val key = rows.map { (friend, since, outlook) -> listOf(friend.uid, friend.name, since, outlook) }
        if (key == shownFriends) return
        shownFriends = key
        binding.friendsList.removeAllViews()
        val onDutyColor = ContextCompat.getColor(this, R.color.progress_normal)
        val offDutyColor = MaterialColors.getColor(binding.friendsList, com.google.android.material.R.attr.colorOutlineVariant)
        for ((friend, since, outlook) in rows) {
            val name = friend.name ?: getString(R.string.friends_unknown_name)
            val row = ItemFriendBinding.inflate(layoutInflater, binding.friendsList, false)
            row.nameText.text = name
            row.statusText.text = if (since != null) {
                getString(R.string.friends_status_on_duty, ShiftFormat.time(since))
            } else {
                getString(R.string.friends_status_off_duty)
            }
            row.outlookText.isVisible = outlook != null
            row.outlookText.text = outlook
            row.dot.backgroundTintList = ColorStateList.valueOf(if (since != null) onDutyColor else offDutyColor)
            row.removeButton.setOnClickListener { confirmRemove(friend.uid, name) }
            binding.friendsList.addView(row.root)
        }
    }

    /** „Voraussichtlich bis 14:10 Uhr (noch 3:20 Std.)“ bzw. „Überstunden seit 14:10 Uhr (bisher 0:25 Std.)“ */
    private fun outlookText(since: Long, now: Long): String {
        val outlook = FriendsMath.dutyOutlook(since, now)
        return getString(
            if (outlook.overtime) R.string.friends_outlook_overtime else R.string.friends_outlook_until,
            ShiftFormat.time(outlook.endMillis),
            ShiftMath.formatDuration(outlook.minutes * ShiftMath.MINUTE_MS),
        )
    }

    private fun renderOutgoing(current: Account) {
        val key = current.outgoing to working
        if (key == shownOutgoing) return
        shownOutgoing = key
        binding.outgoingList.removeAllViews()
        for (code in current.outgoing) {
            val row = ItemOutgoingBinding.inflate(layoutInflater, binding.outgoingList, false)
            row.outgoingText.text = getString(R.string.friends_outgoing_text, FriendsMath.formatCode(code))
            row.outgoingCancel.isEnabled = !working
            row.outgoingCancel.setOnClickListener {
                val id = uid ?: return@setOnClickListener
                write { friendsRepository.cancelRequest(id, code) }
            }
            binding.outgoingList.addView(row.root)
        }
    }

    private fun clearLists() {
        shownIncoming = null
        shownFriends = null
        shownOutgoing = null
        binding.incomingList.removeAllViews()
        binding.friendsList.removeAllViews()
        binding.outgoingList.removeAllViews()
    }

    // ------------------------------------------------------------------ Anmeldung

    private fun onLoginState(state: GoogleLogin.State) {
        loginBusy = state == GoogleLogin.State.Busy
        render()
        when (state) {
            is GoogleLogin.State.Failed -> {
                GoogleLogin.acknowledge()
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.friends_login_failed_title)
                    .setMessage(state.message)
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
            GoogleLogin.State.Reauthenticated -> {
                // Die erneute Bestätigung gibt es nur fürs Löschen des Kontos – dort geht es weiter.
                if (GoogleLogin.consumeReauthentication()) deleteNow()
            }
            else -> Unit
        }
    }

    // ------------------------------------------------------------------ Einrichtung

    private fun finishSetup() {
        val id = uid ?: return
        val existingCode = account?.code
        val name = FriendsMath.cleanName(binding.setupName.text?.toString().orEmpty())
        if (!FriendsMath.isValidName(name)) {
            binding.setupNameLayout.error = getString(R.string.friends_name_error)
            return
        }
        binding.setupNameLayout.error = null
        val visible = binding.setupVisible.isChecked
        val notify = modeFor(binding.setupNotifyGroup.checkedRadioButtonId)
        hideKeyboard()
        write {
            if (existingCode == null) {
                friendsRepository.createAccount(id, name, visible, notify)
            } else {
                // Den Code gibt es schon (unvollständiges Konto): nur ergänzen, was fehlt.
                friendsRepository.setName(id, name)
                friendsRepository.setNotify(id, notify)
                friendsRepository.setVisible(id, visible)
            }
            prefs.adopt(id, visible, notify)
            FriendNotifications.createChannel(this)
            PresenceSync.request(this)
            if (notify != NotifyMode.OFF) askNotificationPermission()
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ------------------------------------------------------------------ Profil

    private fun copyCode() {
        val code = account?.code ?: return
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.friends_code_label), code))
        // Ab Android 13 zeigt das System selbst an, dass etwas kopiert wurde.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.friends_code_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareCode() {
        val code = account?.code ?: return
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, getString(R.string.friends_code_share_text, FriendsMath.formatCode(code)))
        try {
            startActivity(Intent.createChooser(send, getString(R.string.friends_code_share)))
        } catch (e: Exception) {
            copyCode()
        }
    }

    private fun editName() {
        val current = account ?: return
        val id = uid ?: return
        val view = DialogNameBinding.inflate(layoutInflater)
        view.nameInput.setText(current.name.orEmpty())
        view.nameInput.setSelection(view.nameInput.text?.length ?: 0)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.friends_name_dialog_title)
            .setView(view.root)
            .setPositiveButton(R.string.friends_save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            // Eigener Klick, damit der Dialog bei einer ungültigen Eingabe offen bleibt.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = FriendsMath.cleanName(view.nameInput.text?.toString().orEmpty())
                if (!FriendsMath.isValidName(name)) {
                    view.nameLayout.error = getString(R.string.friends_name_error)
                    return@setOnClickListener
                }
                dialog.dismiss()
                if (name != current.name) write { friendsRepository.setName(id, name) }
            }
        }
        dialog.show()
    }

    // ------------------------------------------------------------------ Freunde

    private fun sendRequest() {
        val current = account ?: return
        val code = FriendsMath.normalizeCode(binding.addCode.text?.toString().orEmpty())
        val error = when {
            !FriendsMath.isValidCode(code) -> R.string.friends_code_invalid
            code == current.code -> R.string.friends_code_own
            code in current.outgoing -> R.string.friends_code_pending
            else -> null
        }
        if (error != null) {
            binding.addCodeLayout.error = getString(error)
            return
        }
        binding.addCodeLayout.error = null
        hideKeyboard()
        // Hat mir diese Person selbst schon eine Anfrage geschickt, ist das die Bestätigung.
        val waiting = incoming.firstOrNull { it.code == code }
        write {
            if (waiting != null) {
                friendsRepository.accept(current, waiting)
                snack(getString(R.string.friends_accepted, waiting.name))
            } else {
                friendsRepository.sendRequest(current, code)
                snack(getString(R.string.friends_request_sent))
            }
            binding.addCode.text?.clear()
        }
    }

    private fun confirmRemove(friendUid: String, name: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.friends_remove_title, name))
            .setMessage(R.string.friends_remove_text)
            .setPositiveButton(R.string.friends_remove_confirm) { _, _ ->
                val id = uid ?: return@setPositiveButton
                write { friendsRepository.removeFriend(id, friendUid) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Führt einen Schreibzugriff aus und meldet, wenn er nicht geklappt hat. */
    private fun write(block: suspend () -> Unit) {
        if (working) return
        if (!connected) {
            snack(getString(R.string.friends_offline))
            return
        }
        working = true
        render()
        lifecycleScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: RequestRejectedException) {
                snack(getString(R.string.friends_request_rejected))
            } catch (e: Exception) {
                Log.w(TAG, "Schreiben fehlgeschlagen", e)
                snack(getString(R.string.friends_write_failed))
            } finally {
                working = false
                render()
            }
        }
    }

    // ------------------------------------------------------------------ Abmelden

    private fun confirmSignOut() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.friends_sign_out_title)
            .setMessage(R.string.friends_sign_out_text)
            .setPositiveButton(R.string.friends_sign_out) { _, _ -> signOut() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun signOut() {
        if (leaving) return
        leaving = true
        render()
        lifecycleScope.launch {
            try {
                // Erst zurücknehmen, was dieses Handy gesetzt hat – sonst bliebe es für Freunde
                // "im Dienst" bzw. bekäme weiter Benachrichtigungen.
                if (!PresenceSync.retire(applicationContext)) {
                    snack(getString(R.string.friends_sign_out_offline))
                    return@launch
                }
                unregisterPush(deleteInstallation = false)
                prefs.clearAccount()
                FriendNotifications.cancelAll(this@FriendsActivity)
                // Die Sicherung bleibt im Konto; von diesem Handy wird nur nichts mehr übertragen.
                BackupSync.signedOut(applicationContext)
                Cloud.auth.signOut()
            } finally {
                leaving = false
                render()
            }
        }
    }

    /**
     * Meldet dieses Handy bei Googles Push-Dienst ab; danach kann ihm niemand mehr eine
     * Nachricht schicken. Beim Löschen des Kontos wird zusätzlich die Installations-Kennung
     * selbst bei Firebase gelöscht.
     */
    private suspend fun unregisterPush(deleteInstallation: Boolean) {
        try {
            val messaging = FirebaseMessaging.getInstance()
            messaging.isAutoInitEnabled = false
            withTimeoutOrNull(PUSH_TIMEOUT_MS) {
                messaging.unregister().await()
                if (deleteInstallation) FirebaseInstallations.getInstance().delete().await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Abmelden vom Push-Dienst nicht möglich", e)
        }
    }

    // ------------------------------------------------------------------ Konto löschen

    private fun confirmDelete() {
        var text = getString(R.string.friends_delete_text)
        // Was der Dialog ankündigt, passiert danach auch – selbst wenn er länger offen bleibt.
        val announced = needsFreshLogin()
        if (announced) text += "\n\n" + getString(R.string.friends_delete_reauth_hint)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.friends_delete_title)
            .setMessage(text)
            .setPositiveButton(R.string.friends_delete_confirm) { _, _ -> startDelete(announced) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startDelete(confirmFirst: Boolean) {
        if (Cloud.auth.currentUser == null) return
        if (!connected) {
            snack(getString(R.string.friends_offline))
            return
        }
        // Firebase löscht ein Anmeldekonto nur kurz nach einer Anmeldung. Liegt sie länger
        // zurück, wird die Identität zuerst noch einmal bei Google bestätigt (im Browser).
        if (confirmFirst || needsFreshLogin()) GoogleLogin.reauthenticate(this) else deleteNow()
    }

    private fun needsFreshLogin(): Boolean {
        val lastLogin = Cloud.auth.currentUser?.metadata?.lastSignInTimestamp ?: 0L
        return System.currentTimeMillis() - lastLogin >= RECENT_LOGIN_MS
    }

    private fun deleteNow() {
        val user = Cloud.auth.currentUser ?: return
        if (leaving) return
        leaving = true
        render()
        lifecycleScope.launch {
            var loginNeeded = false
            try {
                PresenceSync.paused {
                    BackupSync.paused {
                        // Ab hier gleicht nichts mehr ab – sonst entstünden nach dem Löschen neue Einträge.
                        prefs.registered = false
                        PresenceSync.cancel(applicationContext)
                        BackupSync.cancel(applicationContext)
                        friendsRepository.deleteAccountData(user.uid)
                        unregisterPush(deleteInstallation = true)
                        user.delete().await()
                    }
                }
                // Die Sicherung im Konto ist gelöscht: Auf dem Handy gilt nichts mehr als gesichert.
                BackupSync.forget(applicationContext)
                prefs.clearAccount()
                FriendNotifications.cancelAll(this@FriendsActivity)
                snack(getString(R.string.friends_delete_done))
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirebaseAuthRecentLoginRequiredException) {
                loginNeeded = true
            } catch (e: Exception) {
                Log.w(TAG, "Konto konnte nicht gelöscht werden", e)
                snack(getString(R.string.friends_delete_failed))
            } finally {
                leaving = false
                render()
            }
            if (loginNeeded) {
                // Die Daten sind schon weg; für das Anmeldekonto braucht es die Bestätigung.
                GoogleLogin.reauthenticate(this@FriendsActivity)
            }
        }
    }

    // ------------------------------------------------------------------ Hilfen

    private fun modeFor(buttonId: Int): NotifyMode = when (buttonId) {
        R.id.notifyOnDuty, R.id.setupNotifyOnDuty -> NotifyMode.ON_DUTY
        R.id.notifyOff, R.id.setupNotifyOff -> NotifyMode.OFF
        else -> NotifyMode.ALWAYS
    }

    private fun buttonFor(mode: NotifyMode): Int = when (mode) {
        NotifyMode.ALWAYS -> R.id.notifyAlways
        NotifyMode.ON_DUTY -> R.id.notifyOnDuty
        NotifyMode.OFF -> R.id.notifyOff
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    private fun snack(text: String) {
        if (isFinishing || isDestroyed) return
        Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG).show()
    }

    private companion object {
        const val TAG = "FriendsActivity"

        /** So oft wird die Anzeige ohne neue Daten aufgefrischt. */
        const val REFRESH_MS = 30_000L
        const val CONNECT_HINT_MS = 6_000L
        const val PUSH_TIMEOUT_MS = 15_000L

        /** Innerhalb dieser Zeit nach einer Anmeldung lässt Firebase das Löschen direkt zu. */
        const val RECENT_LOGIN_MS = 4 * 60_000L
    }
}
