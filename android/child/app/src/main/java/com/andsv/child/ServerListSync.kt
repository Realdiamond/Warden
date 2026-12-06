package com.andsv.child

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex

/**
 * Keeps the owner-signed server pipeline current:
 *
 * 1. Periodically fetches /v1/server-list from each known signed server (main
 *    first, then mirrors — so a dead main cannot block an update relayed by a
 *    mirror) and applies it only if Store verifies the owner signature and the
 *    version is newer. Any failure keeps the cached list governing.
 * 2. Auto-enrolls every unpaired signed destination: a one-time code from a
 *    paired destination (main preferred) is redeemed at the new server. A 409
 *    account_required (account not created there yet) or any other failure
 *    retries later with persisted exponential backoff; the destination's queue
 *    keeps collecting meanwhile and is never discarded.
 *
 * Codes and tokens are never logged.
 */
object ServerListSync {

    private const val FETCH_INTERVAL_MS = 5L * 60 * 1000
    private const val MAX_FETCH_ATTEMPTS = 8
    private val mutex = Mutex()

    suspend fun refresh(context: Context, forceFetch: Boolean = false) {
        // Service loop and SyncWorker can both call this; one run at a time so a
        // destination is never enrolled twice in parallel.
        if (!mutex.tryLock()) return
        try {
            val store = Store(context)
            val now = System.currentTimeMillis()
            if (forceFetch || now - store.lastServerListFetchAt >= FETCH_INTERVAL_MS) {
                store.lastServerListFetchAt = now
                fetchServerList(context, store)
            }
            enrollUnpaired(context, store)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Best-effort: cached list and queues remain exactly as they were.
        } finally {
            mutex.unlock()
        }
    }

    private suspend fun fetchServerList(context: Context, store: Store) {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        store.destinations().forEach { queue.add(it.baseUrl) }
        var attempts = 0
        while (queue.isNotEmpty() && attempts < MAX_FETCH_ATTEMPTS) {
            val url = queue.removeFirst()
            if (!visited.add(url)) continue
            attempts++
            val raw = try {
                Api(url).getServerList()
            } catch (_: Exception) {
                null
            } ?: continue
            when (store.applyServerList(raw)) {
                Store.ApplyResult.APPLIED -> {
                    val list = store.serverList()
                    Diag.log(
                        context,
                        "servers",
                        "applied signed server list v${list.version} (${list.servers.size} server(s))",
                    )
                    // A newly added server may relay an even newer list.
                    store.destinations().forEach { if (it.baseUrl !in visited) queue.add(it.baseUrl) }
                    SyncWorker.scheduleNow(context)
                }
                Store.ApplyResult.UNCHANGED -> {
                    // This server relays the current list; another may relay a newer one.
                }
                Store.ApplyResult.REJECTED ->
                    Diag.log(context, "servers", "rejected a server list relayed by $url; keeping cached list")
            }
        }
    }

    private suspend fun enrollUnpaired(context: Context, store: Store) {
        val now = System.currentTimeMillis()
        val destinations = store.destinations()
        val targets = destinations.filter { !it.isPaired && it.nextEnrollAttemptAt <= now }
        if (targets.isEmpty()) return
        // Code sources in preference order: main first, then any paired mirror.
        // The mirror fallback is what lets a new main enroll when the old main
        // was demoted to mirror (or its token was rejected and cleared).
        val sources = destinations.filter { it.isPaired }
        if (sources.isEmpty()) return // manual main pairing comes first

        for (target in targets) {
            // The signed list may have changed while enrolling an earlier target.
            if (!store.isCurrentDestination(target)) continue
            var enrolled = false
            var lastError = "no_code_source"
            for (source in sources.filter { it.id != target.id && store.isCurrentDestination(it) }) {
                val sourceToken = source.deviceToken ?: continue
                val codeResult = try {
                    Api(source.baseUrl).requestEnrollmentCode(sourceToken)
                } catch (_: Exception) {
                    EnrollmentCodeResult.Failure(0, "network_error")
                }
                val code = when (codeResult) {
                    is EnrollmentCodeResult.Success -> codeResult.code
                    is EnrollmentCodeResult.Failure -> {
                        lastError = codeResult.error
                        continue
                    }
                }
                val result = try {
                    Api(target.baseUrl).enroll(
                        code = code,
                        mainUrl = source.baseUrl,
                        deviceName = Build.MODEL ?: "Android device",
                        appVersion = BuildConfig.VERSION_NAME,
                    )
                } catch (_: Exception) {
                    PairResult.Failure(0, "network_error")
                }
                when (result) {
                    is PairResult.Success -> {
                        // Discard the token if the destination left the signed
                        // list while enrollment was in flight.
                        if (store.updateDestinationCredentials(target.id, result.deviceId, result.deviceToken)) {
                            Diag.log(context, "servers", "connected to ${target.name}; queued copy will drain", target.id)
                            SyncWorker.scheduleNow(context)
                        }
                        enrolled = true
                    }
                    is PairResult.Failure -> {
                        lastError = result.error
                        if (result.httpCode == 409 && result.error == "account_required") {
                            // Account not created on that server yet. Retrying
                            // with another code source cannot help; back off.
                            break
                        }
                        // Other failures may be source-specific; try the next source.
                    }
                }
                if (enrolled) break
            }
            if (!enrolled) {
                store.recordEnrollFailure(target.id)
                val why = if (lastError == "account_required") {
                    "account not ready on ${target.name} yet"
                } else {
                    "connecting to ${target.name} failed ($lastError)"
                }
                Diag.log(context, "servers", "$why; queued copy kept, will retry", target.id)
            }
        }
    }
}
