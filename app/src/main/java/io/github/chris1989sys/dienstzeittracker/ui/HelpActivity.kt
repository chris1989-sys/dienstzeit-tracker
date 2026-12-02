package io.github.chris1989sys.dienstzeittracker.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.databinding.ActivityHelpBinding
import io.github.chris1989sys.dienstzeittracker.util.OemSettings
import io.github.chris1989sys.dienstzeittracker.util.SystemSettings

/** Hilfe-Seite mit kurzen Hinweisen und direkten Sprüngen in die passenden Einstellungen. */
class HelpActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val binding = ActivityHelpBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarPadding(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.notificationButton.setOnClickListener { SystemSettings.openNotificationSettings(this) }

        binding.batteryButton.setOnClickListener {
            if (SystemSettings.isIgnoringBatteryOptimizations(this)) {
                toast(R.string.help_battery_already)
            } else if (!SystemSettings.tryStart(this, SystemSettings.batteryExemptionIntent(this))) {
                SystemSettings.openAppDetails(this)
            }
        }

        binding.oemButton.setOnClickListener {
            if (!OemSettings.open(this)) {
                SystemSettings.openAppDetails(this)
                toast(R.string.help_oem_fallback)
            }
        }

        binding.friendsButton.setOnClickListener { startActivity(Intent(this, FriendsActivity::class.java)) }
    }

    private fun toast(textRes: Int) = Toast.makeText(this, textRes, Toast.LENGTH_LONG).show()
}
