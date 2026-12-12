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
import com.andsv.parent.databinding.ActivityThreadBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One conversation, read from the phone's saved copy. The newest page loads first and
 * "Load older messages" walks further back. The in-chat search deliberately ignores the
 * day filter, so it finds a match from any saved day — unlike the web dashboard, where a
 * thread search could only see the chosen day unless the list search was active.
 */
class ThreadActivity : AppCompatActivity() {

    private lateinit var binding: ActivityThreadBinding
    private lateinit var db: LocalDb
    private lateinit var adapter: MessageAdapter

    private var deviceId: String = ""
    private var serverId: String = "cloudflare"
    private var app: String = ""
    private var conversation: String = ""
    private var dayStart: String? = null

    private var endReached = false
    private var searching = false
    private val searchHandler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = LocalDb(this)
        serverId = Store(this).currentServerId
        deviceId = intent.getStringExtra("deviceId") ?: ""
        app = intent.getStringExtra("app") ?: ""
        conversation = intent.getStringExtra("conversation") ?: ""
        dayStart = intent.getStringExtra("dayStart")
        if (deviceId.isEmpty() || app.isEmpty() || conversation.isEmpty()) {
            finish()
            return
        }
        binding = ActivityThreadBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.title.text = conversation

        adapter = MessageAdapter()
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        binding.search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchRunnable?.let { searchHandler.removeCallbacks(it) }
                searchRunnable = Runnable { loadInitial() }
                searchHandler.postDelayed(searchRunnable!!, 300)
            }
        })
        binding.clearSearch.setOnClickListener {
            binding.search.setText("")
            loadInitial()
        }
        binding.loadOlder.setOnClickListener { loadOlder() }

        loadInitial()
    }

    override fun onDestroy() {
        searchRunnable?.let { searchHandler.removeCallbacks(it) }
        db.close()
        super.onDestroy()
    }

    private fun currentQuery(): String? {
        val q = binding.search.text?.toString()?.trim().orEmpty()
        return q.ifEmpty { null }
    }

    private fun loadInitial() {
        val query = currentQuery()
        searching = query != null
        lifecycleScope.launch(Dispatchers.IO) {
            val page = db.messages(serverId, deviceId, app, conversation, dayStart, query, null)
            withContext(Dispatchers.Main) {
                adapter.setRows(page.reversed())
                endReached = page.size < PAGE_SIZE
                binding.endLine.visibility = if (endReached) View.VISIBLE else View.GONE
                binding.loadOlder.visibility = if (endReached) View.GONE else View.VISIBLE
                binding.matchCount.text = if (searching) {
                    getString(R.string.match_count, adapter.messageCount())
                } else {
                    ""
                }
                if (adapter.itemCount > 0) binding.list.scrollToPosition(adapter.itemCount - 1)
            }
        }
    }

    private fun loadOlder() {
        val oldest = adapter.first() ?: return
        val before = "${oldest.capturedAt}|${oldest.id}"
        val query = currentQuery()
        lifecycleScope.launch(Dispatchers.IO) {
            val page = db.messages(serverId, deviceId, app, conversation, dayStart, query, before)
            withContext(Dispatchers.Main) {
                adapter.prepend(page.reversed())
                endReached = page.size < PAGE_SIZE
                binding.endLine.visibility = if (endReached) View.VISIBLE else View.GONE
                binding.loadOlder.visibility = if (endReached) View.GONE else View.VISIBLE
                if (searching) binding.matchCount.text = getString(R.string.match_count, adapter.messageCount())
            }
        }
    }

    companion object {
        const val PAGE_SIZE = 500
    }
}
