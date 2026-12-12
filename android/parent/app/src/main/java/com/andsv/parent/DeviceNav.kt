package com.andsv.parent

import android.content.Intent
import android.graphics.Typeface
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat

/**
 * The floating bottom tab bar shared by every device screen — Today, Chats,
 * Alerts, Calls, Location — the same sections as the web dashboard's device
 * tabs, so the parent can move between them without going back. Every tab is
 * an icon plus a label; the current tab sits in a brand pill and does nothing
 * when tapped again.
 */
object DeviceNav {

    enum class Tab(val activity: Class<out AppCompatActivity>) {
        TODAY(DeviceActivity::class.java),
        CHATS(ChatsActivity::class.java),
        ALERTS(AlertsActivity::class.java),
        CALLS(CallsActivity::class.java),
        LOCATION(LocationActivity::class.java),
        MENU(MenuActivity::class.java),
    }

    private data class TabViews(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView,
    )

    fun bind(
        nav: View,
        activity: AppCompatActivity,
        current: Tab,
        deviceId: String,
        deviceName: String,
    ) {
        val tabs = mapOf(
            Tab.TODAY to TabViews(
                nav.findViewById(R.id.navToday),
                nav.findViewById(R.id.navTodayIcon),
                nav.findViewById(R.id.navTodayLabel),
            ),
            Tab.CHATS to TabViews(
                nav.findViewById(R.id.navChats),
                nav.findViewById(R.id.navChatsIcon),
                nav.findViewById(R.id.navChatsLabel),
            ),
            Tab.ALERTS to TabViews(
                nav.findViewById(R.id.navAlerts),
                nav.findViewById(R.id.navAlertsIcon),
                nav.findViewById(R.id.navAlertsLabel),
            ),
            Tab.CALLS to TabViews(
                nav.findViewById(R.id.navCalls),
                nav.findViewById(R.id.navCallsIcon),
                nav.findViewById(R.id.navCallsLabel),
            ),
            Tab.LOCATION to TabViews(
                nav.findViewById(R.id.navLocation),
                nav.findViewById(R.id.navLocationIcon),
                nav.findViewById(R.id.navLocationLabel),
            ),
            Tab.MENU to TabViews(
                nav.findViewById(R.id.navMenu),
                nav.findViewById(R.id.navMenuIcon),
                nav.findViewById(R.id.navMenuLabel),
            ),
        )
        for ((tab, views) in tabs) {
            if (tab == current) {
                views.container.setBackgroundResource(R.drawable.tab_pill)
                ImageViewCompat.setImageTintList(
                    views.icon,
                    ContextCompat.getColorStateList(activity, R.color.brand),
                )
                views.label.setTextColor(ContextCompat.getColor(activity, R.color.brand))
                views.label.setTypeface(views.label.typeface, Typeface.BOLD)
            } else {
                ImageViewCompat.setImageTintList(
                    views.icon,
                    ContextCompat.getColorStateList(activity, R.color.muted),
                )
                views.label.setTextColor(ContextCompat.getColor(activity, R.color.muted))
                views.container.setOnClickListener {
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
