package com.andsv.parent

import android.content.Context

/**
 * Local settings for the parent app: which server is being viewed, and the signed-in
 * account token (JWT) for each server.
 *
 * Each server has its own token, so switching from Cloudflare to AWS (or back) does not
 * sign the parent out of the other server. The saved message copy in [LocalDb] is keyed
 * by server + device, so the two servers' copies never mix.
 *
 * Signing out deliberately clears ONLY the token. It never touches the saved copy in
 * [LocalDb]: the copy is only read after a fresh sign-in, so the password still protects
 * it. The copy is erased only when the parent explicitly asks, via
 * [LocalDb.erase] (the "erase saved copy on this phone" button).
 */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("andsv_parent", Context.MODE_PRIVATE)

    /** The server being viewed right now: "cloudflare" or "aws". */
    var currentServerId: String
        get() = prefs.getString("currentServerId", "cloudflare") ?: "cloudflare"
        set(value) {
            prefs.edit().putString("currentServerId", value).apply()
        }

    /** The server being viewed, from the owner-signed list (or the built-in defaults). */
    val currentServer: ServerInfo
        get() = Api.defaultServers().firstOrNull { it.id == currentServerId }
            ?: Api.defaultServers().first()

    /** API address of the server being viewed. */
    var baseUrl: String
        get() = prefs.getString("baseUrl_$currentServerId", currentServer.url)
            ?: currentServer.url
        set(value) {
            prefs.edit().putString("baseUrl_$currentServerId", value).apply()
        }

    /** Sign-in token for the server being viewed. */
    var token: String?
        get() = prefs.getString("token_$currentServerId", null)
        set(value) {
            prefs.edit().putString("token_$currentServerId", value).apply()
        }

    /** Sign-in token for one server, by id. */
    fun tokenFor(serverId: String): String? = prefs.getString("token_$serverId", null)

    fun setToken(serverId: String, value: String?) {
        prefs.edit().putString("token_$serverId", value).apply()
    }

    val isLoggedIn: Boolean
        get() = !token.isNullOrEmpty()

    /** Sign out of the server being viewed. The saved copy stays on this phone. */
    fun signOut() {
        prefs.edit().remove("token_$currentServerId").apply()
    }

    /** Sign out of every server. The saved copy still stays on this phone. */
    fun signOutAll() {
        val edit = prefs.edit()
        for (server in Api.defaultServers()) edit.remove("token_${server.id}")
        edit.apply()
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://andsv-api.homegoing.workers.dev"
    }
}
