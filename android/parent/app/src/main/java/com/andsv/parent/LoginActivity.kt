package com.andsv.parent

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.andsv.parent.databinding.ActivityLoginBinding
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var store: Store
    private lateinit var pinStorage: PinStorage
    private var signup = false

    /**
     * The PIN lock runs before anything else in the app, on every launch. Until the
     * parent types the right 4 digits (or sets one on first launch), nothing here can
     * be reached — not the sign-in screen and not the device list. Going back from
     * the lock screen closes the app instead of letting anyone past it.
     */
    private val pinGate = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) showLoginOrDevices() else finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        pinStorage = PinStorage(this)
        if (savedInstanceState == null) {
            val pinIntent = Intent(this, PinLockActivity::class.java)
            pinIntent.putExtra(
                PinLockActivity.EXTRA_MODE,
                if (pinStorage.isSet) PinLockActivity.MODE_UNLOCK else PinLockActivity.MODE_SET,
            )
            pinGate.launch(pinIntent)
        }
    }

    private fun showLoginOrDevices() {
        if (store.isLoggedIn) {
            goToDevices()
            return
        }
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        renderServerCards()
        binding.baseUrl.setText(store.baseUrl)

        binding.toggle.setOnClickListener {
            signup = !signup
            binding.submit.text = getString(if (signup) R.string.create_account else R.string.sign_in)
            binding.toggle.text = getString(if (signup) R.string.have_account else R.string.no_account)
        }
        binding.submit.setOnClickListener { submit() }
    }

    /** The servers as two big cards to tap — the current one has a blue ring. */
    private fun renderServerCards() {
        val servers = Api.defaultServers()
        binding.serverCards.removeAllViews()
        for (server in servers) {
            val selected = server.id == store.currentServerId
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(
                    if (selected) R.drawable.card_selected else R.drawable.card_bg,
                )
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(0, 0, 0, dp(10)) }
                isClickable = true
                isFocusable = true
            }
            val nameView = TextView(this).apply {
                text = server.name
                setTextColor(ContextCompat.getColor(this@LoginActivity, R.color.ink))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, Typeface.BOLD)
            }
            val urlView = TextView(this).apply {
                text = server.url
                setTextColor(ContextCompat.getColor(this@LoginActivity, R.color.muted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
            card.addView(nameView)
            card.addView(urlView)
            card.setOnClickListener {
                if (store.currentServerId != server.id) {
                    store.currentServerId = server.id
                    binding.baseUrl.setText(store.baseUrl)
                    renderServerCards()
                }
            }
            binding.serverCards.addView(card)
        }
    }

    private fun showError(message: String) {
        binding.status.text = message
        binding.status.visibility = View.VISIBLE
    }

    private fun submit() {
        val email = binding.email.text.toString().trim()
        val password = binding.password.text.toString()
        if (email.isEmpty() || password.length < 8) {
            showError(getString(R.string.bad_creds))
            return
        }
        store.baseUrl = binding.baseUrl.text.toString().trim()
        binding.submit.isEnabled = false
        binding.status.visibility = View.GONE

        lifecycleScope.launch {
            when (val result = Api(store.baseUrl).authenticate(email, password, signup)) {
                is AuthResult.Success -> {
                    store.token = result.token
                    goToDevices()
                }
                is AuthResult.Failure -> {
                    binding.submit.isEnabled = true
                    showError(getString(R.string.sign_in_failed, result.error))
                }
            }
        }
    }

    private fun goToDevices() {
        startActivity(Intent(this, DevicesActivity::class.java))
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
