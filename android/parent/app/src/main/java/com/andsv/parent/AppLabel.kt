package com.andsv.parent

/**
 * Real names for the apps the monitored phone reports. The server stores the app as
 * the package name the phone saw ("com.zhiliaoapp.musically") or, for some captures,
 * a short name ("musically") — the parent must never see those raw values. The
 * picker lists every app the family actually uses, even one with no messages saved
 * yet, so the parent can pick it and see that it is empty instead of wondering
 * where the app went.
 */
object AppLabel {

    /** (stored app value, display name) for every app the family uses. */
    val KNOWN_APPS: List<Pair<String, String>> = listOf(
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok",
        "com.facebook.orca" to "Messenger",
        "com.instagram.android" to "Instagram",
        "com.snapchat.android" to "Snapchat",
        "com.telegram.messenger" to "Telegram",
        "com.facebook.katana" to "Facebook",
    )

    private val BY_VALUE: Map<String, String> = buildMap {
        for ((value, label) in KNOWN_APPS) put(value, label)
        // Short names the capture sometimes stores instead of the package.
        put("whatsapp", "WhatsApp")
        put("musically", "TikTok")
        put("tiktok", "TikTok")
        put("messenger", "Messenger")
        put("orca", "Messenger")
        put("instagram", "Instagram")
        put("snapchat", "Snapchat")
        put("telegram", "Telegram")
        put("facebook", "Facebook")
    }

    /** Display name for a stored app value. Never returns a raw package name. */
    fun label(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return "Unknown app"
        BY_VALUE[value]?.let { return it }
        BY_VALUE[value.lowercase()]?.let { return it }
        if (value == "android") return "Android system"
        // Unknown package: show the last part as a name ("com.example.chat" -> "Chat").
        val last = value.substringAfterLast('.')
        if (last.isNotEmpty() && last != value) {
            return last.replaceFirstChar { it.uppercase() }
        }
        return value.replaceFirstChar { it.uppercase() }
    }

    /**
     * Picker values: every known app first, then any other app that already has saved
     * messages, so no app the phone actually uses is ever missing from the list.
     */
    fun pickerValues(savedApps: List<String>): List<String> {
        val out = mutableListOf<String>()
        for ((value, _) in KNOWN_APPS) out.add(value)
        for (app in savedApps) {
            if (app !in out && !BY_VALUE.containsKey(app)) out.add(app)
        }
        return out
    }
}
