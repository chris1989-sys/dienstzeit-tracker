package io.github.chris1989sys.dienstzeittracker.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.core.app.TaskStackBuilder
import io.github.chris1989sys.dienstzeittracker.friends.GoogleLogin

/**
 * Empfängt den Rücksprung aus dem Browser nach der Google-Anmeldung: Google leitet am Ende auf
 * eine Adresse mit dem eigenen Schema dieser App um, und Android startet dafür diese Seite.
 * Sie hat keine Oberfläche – sie reicht das Ergebnis an [GoogleLogin] weiter und holt die
 * Freunde-Seite wieder nach vorn (der Browser-Reiter darüber schließt sich dabei).
 *
 * Die Adresse kann jede App auf dem Handy aufrufen; was nicht zu einer hier begonnenen
 * Anmeldung gehört, wird deshalb ohne jede Wirkung verworfen.
 */
class LoginRedirectActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        if (uri != null && GoogleLogin.onRedirect(this, uri)) {
            val friends = Intent(this, FriendsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (isTaskRoot) {
                // Die App war nicht mehr offen: Startseite darunterlegen, damit "Zurück" dorthin führt.
                TaskStackBuilder.create(this).addNextIntentWithParentStack(friends).startActivities()
            } else {
                startActivity(friends)
            }
        }
        finish()
    }
}
