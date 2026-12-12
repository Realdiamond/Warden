package com.andsv.parent

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.andsv.parent.databinding.ActivityChatsBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Native Chats: conversations saved on this phone, from the phone's own SQLite database —
 * not the browser. Loading, searching, and signing out behave like the fixed web dashboard:
 * "Load all messages" keeps tapping "Load more" by itself until the end; signing out never
 * deletes the saved copy; the search word is kept per app; and switching apps never wipes it.
 */
class ChatsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityChatsBinding
    private lateinit var store: Store
    private lateinit var db: LocalDb
    private lateinit var sync: ChatSync
    private lateinit var adapter: ConversationAdapter

    private var deviceId: String = ""
    private var serverId: String = "cloudflare"

    private val dayOptions = listOf(
        "All days" to null,
        "Today" to 0,
        "Yesterday" to 1,
        "Last 7 days" to 7,
    )
    private var dayIndex = 0
    private var appValues: List<String?> = listOf(null)
    private var appIndex = 0
    private var settingSearchText = false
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
        sync = ChatSync.fromApi(Api(store.baseUrl, store.tokenFor(serverId)), db, serverId, deviceId)
        binding = ActivityChatsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = intent.getStringExtra("deviceName") ?: getString(R.string.app_name)
        binding.serverLine.text = store.currentServer.name

        adapter = ConversationAdapter(emptyList()) { row ->
            val intent = Intent(this, ThreadActivity::class.java)
            intent.putExtra("deviceId", deviceId)
            intent.putExtra("deviceName", binding.title.text.toString())
            intent.putExtra("app", row.app)
            intent.putExtra("conversation", row.conversation)
            intent.putExtra("dayStart", dayStartIso())
            startActivity(intent)
        }
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        binding.daySpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, dayOptions.map { it.first },
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.daySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                if (dayIndex != pos) {
                    dayIndex = pos
                    refreshList()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
        binding.appSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                if (appIndex != pos) {
                    appIndex = pos
                    restoreSearchWord()
                    refreshList()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }

        binding.search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (settingSearchText) return
                searchRunnable?.let { searchHandler.removeCallbacks(it) }
                val query = s?.toString() ?: ""
                searchRunnable = Runnable {
                    saveSearchWord(query)
                    refreshList()
                }
                searchHandler.postDelayed(searchRunnable!!, 300)
            }
        })

        binding.loadMore.setOnClickListener { loadMore() }
        binding.loadAll.setOnClickListener { loadAll() }
        binding.stopLoading.setOnClickListener { stopLoading() }
        binding.syncNew.setOnClickListener { syncNew() }
        binding.eraseSaved.setOnClickListener { askErase() }
        DeviceNav.bind(
            binding.bottomNav.root, this, DeviceNav.Tab.CHATS,
            deviceId, binding.title.text.toString(),
        )

        refreshAppSpinner()
        restoreSearchWord()
        refreshList()
        refreshSavedLine()
    }

    override fun onDestroy() {
        loadJob?.cancel()
        searchRunnable?.let { searchHandler.removeCallbacks(it) }
        db.close()
        super.onDestroy()
    }

    private fun currentApp(): String? = appValues.getOrNull(appIndex)

    private fun dayStartIso(): String? {
        val daysBack = dayOptions[dayIndex].second ?: return null
        val zone = ZoneId.systemDefault()
        val start = LocalDate.now(zone).minusDays(daysBack.toLong()).atStartOfDay(zone).toInstant()
        return DateTimeFormatter.ISO_INSTANT.format(start)
    }

    private fun dayStartInstant(): Instant? = dayStartIso()?.let { Instant.parse(it) }

    private fun refreshAppSpinner() {
        lifecycleScope.launch(Dispatchers.IO) {
            val apps = db.savedApps(serverId, deviceId)
            withContext(Dispatchers.Main) {
                val selected = currentApp()
                appValues = listOf(null) + apps
                val labels = listOf(getString(R.string.all_apps)) + apps.map { it.substringAfterLast('.') }
                binding.appSpinner.adapter = ArrayAdapter(
                    this@ChatsActivity,
                    android.R.layout.simple_spinner_item,
                    labels,
                ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
                val restored = appValues.indexOf(selected).takeIf { it >= 0 } ?: 0
                appIndex = restored
                binding.appSpinner.setSelection(restored)
            }
        }
    }

    /** Put the saved search word for the current app back into the box. */
    private fun restoreSearchWord() {
        val app = currentApp() ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            val word = db.searchWordFor(serverId, deviceId, app)
            withContext(Dispatchers.Main) {
                settingSearchText = true
                binding.search.setText(word)
                binding.search.setSelection(word.length)
                settingSearchText = false
            }
        }
    }

    private fun saveSearchWord(query: String) {
        val app = currentApp() ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            db.putSearchWord(serverId, deviceId, app, query)
        }
    }

    private fun refreshList() {
        val app = currentApp()
        val dayStart = dayStartIso()
        val query = binding.search.text?.toString() ?: ""
        lifecycleScope.launch(Dispatchers.IO) {
            val rows = db.conversations(serverId, deviceId, app, dayStart, query)
            withContext(Dispatchers.Main) {
                adapter.update(rows)
                binding.empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun refreshSavedLine() {
        lifecycleScope.launch(Dispatchers.IO) {
            val count = db.countEvents(serverId, deviceId, "message", "chat")
            val mb = db.storedBytes(this@ChatsActivity) / 1_048_576.0
            withContext(Dispatchers.Main) {
                binding.savedLine.text = getString(R.string.saved_on_phone, count, mb)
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
                    refreshAppSpinner()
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
                val startCount = db.countEvents(serverId, deviceId, "message")
                val result = sync.loadAll(dayStartInstant()) { savedSoFar, batches, endReached ->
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
                    refreshAppSpinner()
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

    private fun syncNew() {
        setLoading(true)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                sync.syncNew()
                withContext(Dispatchers.Main) {
                    binding.progress.text = getString(R.string.synced_new)
                    refreshList()
                    refreshAppSpinner()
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

    private fun askErase() {
        AlertDialog.Builder(this)
            .setTitle(R.string.erase_saved_copy)
            .setMessage(R.string.erase_saved_confirm)
            .setPositiveButton(R.string.erase) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    db.erase(serverId, deviceId)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@ChatsActivity, R.string.erased, Toast.LENGTH_SHORT,
                        ).show()
                        refreshList()
                        refreshAppSpinner()
                        refreshSavedLine()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun setLoading(loading: Boolean) {
        binding.loadMore.isEnabled = !loading
        binding.loadAll.isEnabled = !loading
        binding.syncNew.isEnabled = !loading
        binding.stopLoading.visibility = if (loading) View.VISIBLE else View.GONE
        if (loading) binding.progress.text = getString(R.string.loading)
    }
}
