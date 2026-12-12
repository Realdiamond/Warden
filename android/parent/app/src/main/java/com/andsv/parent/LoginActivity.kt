package com.andsv.parent

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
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
        val servers = Api.defaultServers()
        binding.serverSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, servers.map { it.name },
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.serverSpinner.setSelection(
            servers.indexOfFirst { it.id == store.currentServerId }.takeIf { it >= 0 } ?: 0,
        )
        binding.serverSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                val chosen = servers[pos]
                if (store.currentServerId != chosen.id) {
                    store.currentServerId = chosen.id
                    binding.baseUrl.setText(store.baseUrl)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
        binding.baseUrl.setText(store.baseUrl)

        binding.toggle.setOnClickListener {
            signup = !signup
            binding.submit.text = getString(if (signup) R.string.create_account else R.string.sign_in)
            binding.toggle.text = getString(if (signup) R.string.have_account else R.string.no_account)
        }
        binding.submit.setOnClickListener { submit() }
    }

    private fun submit() {
        val email = binding.email.text.toString().trim()
        val password = binding.password.text.toString()
        if (email.isEmpty() || password.length < 8) {
            Toast.makeText(this, R.string.bad_creds, Toast.LENGTH_SHORT).show()
            return
        }
        store.baseUrl = binding.baseUrl.text.toString().trim()
        binding.submit.isEnabled = false
        binding.status.text = ""

        lifecycleScope.launch {
            when (val result = Api(store.baseUrl).authenticate(email, password, signup)) {
                is AuthResult.Success -> {
                    store.token = result.token
                    goToDevices()
                }
                is AuthResult.Failure -> {
                    binding.submit.isEnabled = true
                    binding.status.text = getString(R.string.sign_in_failed, result.error)
                }
            }
        }
    }

    private fun goToDevices() {
        startActivity(Intent(this, DevicesActivity::class.java))
        finish()
    }
}
