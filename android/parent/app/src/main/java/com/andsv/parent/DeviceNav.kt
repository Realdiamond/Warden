package com.andsv.parent

import android.content.Intent
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * The bottom tab bar shared by every device screen — Today, Chats, Alerts, Calls,
 * Location — the same sections as the web dashboard's device tabs, so the parent can
 * move between them without going back. Every tab opens the same device; only the
 * section changes. The current tab is shown in the brand colour and does nothing
 * when tapped again.
 */
object DeviceNav {

    enum class Tab(val activity: Class<out AppCompatActivity>) {
        TODAY(DeviceActivity::class.java),
        CHATS(ChatsActivity::class.java),
        ALERTS(AlertsActivity::class.java),
        CALLS(CallsActivity::class.java),
        LOCATION(LocationActivity::class.java),
    }

    fun bind(
        nav: View,
        activity: AppCompatActivity,
        current: Tab,
        deviceId: String,
        deviceName: String,
    ) {
        val buttons = mapOf(
            Tab.TODAY to nav.findViewById<TextView>(R.id.navToday),
            Tab.CHATS to nav.findViewById<TextView>(R.id.navChats),
            Tab.ALERTS to nav.findViewById<TextView>(R.id.navAlerts),
            Tab.CALLS to nav.findViewById<TextView>(R.id.navCalls),
            Tab.LOCATION to nav.findViewById<TextView>(R.id.navLocation),
        )
        for ((tab, button) in buttons) {
            if (tab == current) {
                button.setTextColor(
                    ContextCompat.getColor(activity, R.color.brand),
                )
                button.setTypeface(button.typeface, android.graphics.Typeface.BOLD)
            } else {
                button.setTextColor(
                    ContextCompat.getColor(activity, R.color.muted),
                )
                button.setOnClickListener {
                    val intent = Intent(activity, tab.activity)
                    intent.putExtra("deviceId", deviceId)
                    intent.putExtra("deviceName", deviceName)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    activity.startActivity(intent)
                    activity.overridePendingTransition(0, 0)
                    activity.finish()
                }
            }
        }
    }
}
