package com.andsv.parent

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.andsv.parent.databinding.ActivityAlertsBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Alerts tab: notification messages saved on this phone, newest first — the same
 * local-save idea as Chats, but for notifications. Messenger, which only ever sends
 * notifications and no on-screen chats, lives here: its 277 messages are alerts,
 * not chats, and this tab says so instead of counting them as chats. Loading, saving,
 * and signing out behave like Chats: "Load all alerts" keeps loading until the end,
 * and signing out never deletes the saved copy.
 */
class AlertsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAlertsBinding
    private lateinit var store: Store
    private lateinit var db: LocalDb
    private lateinit var sync: ChatSync
    private lateinit var adapter: AlertAdapter

    private var deviceId: String = ""
    private var serverId: String = "cloudflare"

    /** Alerts currently shown, so "Load older alerts" can append the next page. */
    private var shown: List<LocalDb.StoredEvent> = emptyList()

    private val searchHandler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null
    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        db = LocalDb(this)
        serverId = store.currentServerId
        deviceId = intent.getStringExtra("deviceId") ?: ""
        if (deviceId.isEmpty()) {
            finish()
            return
        }
        sync = ChatSync.fromApiForSource(
            Api(store.baseUrl, store.tokenFor(serverId)), db, serverId, deviceId, "notification",
        )
        binding = ActivityAlertsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = getString(R.string.alerts_title)
        binding.serverLine.text =
            "${intent.getStringExtra("deviceName") ?: getString(R.string.app_name)} · ${store.currentServer.name}"

        adapter = AlertAdapter(emptyList())
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        binding.search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchRunnable?.let { searchHandler.removeCallbacks(it) }
                searchRunnable = Runnable { refreshList() }
                searchHandler.postDelayed(searchRunnable!!, 300)
            }
        })

        binding.loadMore.setOnClickListener { loadMore() }
        binding.loadAll.setOnClickListener { loadAll() }
        binding.stopLoading.setOnClickListener { stopLoading() }
        binding.loadOlder.setOnClickListener { loadOlder() }
        DeviceNav.bind(
            binding.bottomNav.root, this, DeviceNav.Tab.ALERTS,
            deviceId, intent.getStringExtra("deviceName") ?: "",
        )

        refreshList()
        refreshSavedLine()
    }

    override fun onDestroy() {
        loadJob?.cancel()
        searchRunnable?.let { searchHandler.removeCallbacks(it) }
        db.close()
        super.onDestroy()
    }

    private fun currentQuery(): String = binding.search.text?.toString() ?: ""

    private fun refreshList() {
        val query = currentQuery()
        lifecycleScope.launch(Dispatchers.IO) {
            val rows = db.alertMessages(serverId, deviceId, query, null)
            withContext(Dispatchers.Main) {
                shown = rows
                adapter.update(rows)
                binding.empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
                binding.loadOlder.visibility = if (rows.size < 500) View.GONE else View.VISIBLE
            }
        }
    }

    /** Append the next 500 saved alerts, so thousands of alerts can be walked. */
    private fun loadOlder() {
        val last = shown.lastOrNull() ?: return
        val before = "${last.capturedAt}|${last.id}"
        val query = currentQuery()
        lifecycleScope.launch(Dispatchers.IO) {
            val rows = db.alertMessages(serverId, deviceId, query, before)
            withContext(Dispatchers.Main) {
                shown = shown + rows
                adapter.update(shown)
                binding.loadOlder.visibility = if (rows.size < 500) View.GONE else View.VISIBLE
            }
        }
    }

    private fun refreshSavedLine() {
        lifecycleScope.launch(Dispatchers.IO) {
            val count = db.countEvents(serverId, deviceId, "message", "notification")
            val mb = db.storedBytes(this@AlertsActivity) / 1_048_576.0
            withContext(Dispatchers.Main) {
                binding.savedLine.text = getString(R.string.alerts_saved, count, mb)
            }
        }
    }

    private fun loadMore() {
        setLoading(true)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val result = sync.loadMore()
                withContext(Dispatchers.Main) {
                    binding.progress.text = if (result.endReached) {
                        getString(R.string.end_of_list)
                    } else {
                        getString(R.string.loaded_total, result.loadedTotal)
                    }
                    refreshList()
                    refreshSavedLine()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    binding.progress.text = getString(R.string.load_failed, e.message ?: "")
                }
            } finally {
                withContext(Dispatchers.Main) { setLoading(false) }
            }
        }
    }

    private fun loadAll() {
        setLoading(true)
        loadJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val startCount = db.countEvents(serverId, deviceId, "message", "notification")
                val result = sync.loadAll(dayStart = null) { savedSoFar, batches, endReached ->
                    runOnUiThread {
                        val more = savedSoFar - startCount
                        binding.progress.text = getString(R.string.loading_progress, more, batches)
                        if (endReached) binding.progress.text = getString(R.string.end_of_list)
                    }
                }
                withContext(Dispatchers.Main) {
                    when {
                        result.error != null -> binding.progress.text =
                            getString(R.string.load_failed, result.error)
                        result.endReached -> binding.progress.text = getString(R.string.end_of_list)
                        result.stoppedEarly -> binding.progress.text =
                            getString(R.string.stopped_early, result.loadedTotal)
                        else -> binding.progress.text =
                            getString(R.string.loaded_total, result.loadedTotal)
                    }
                    refreshList()
                    refreshSavedLine()
                }
            } catch (e: CancellationException) {
                withContext(Dispatchers.Main) {
                    binding.progress.text = getString(R.string.stopped_early, 0L)
                    refreshList()
                    refreshSavedLine()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    binding.progress.text = getString(R.string.load_failed, e.message ?: "")
                }
            } finally {
                withContext(Dispatchers.Main) { setLoading(false) }
            }
        }
    }

    private fun stopLoading() {
        loadJob?.cancel()
    }

    private fun setLoading(loading: Boolean) {
        binding.loadMore.isEnabled = !loading
        binding.loadAll.isEnabled = !loading
        binding.stopLoading.visibility = if (loading) View.VISIBLE else View.GONE
        if (loading) binding.progress.text = getString(R.string.loading)
    }
}
