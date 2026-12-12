package com.andsv.parent

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.andsv.parent.databinding.ActivityPinLockBinding

/**
 * The 4-digit PIN lock screen. Three jobs, chosen by [EXTRA_MODE]:
 *
 * - [MODE_SET]: first launch, or after a forgotten PIN. Type a new PIN, then type it
 *   again to confirm. The app cannot be used until a PIN is set.
 * - [MODE_UNLOCK]: every later launch. Type the PIN to get into the app. Going back
 *   closes the app instead of letting anyone past the lock.
 * - [MODE_CHANGE]: from inside the app. Type the current PIN, then a new PIN twice.
 *
 * There is no way past this screen without the PIN, except "Forgot PIN", which signs
 * the parent out and erases the PIN — so getting back in still needs the parent's
 * account email and password. No biometric unlock.
 */
class PinLockActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPinLockBinding
    private lateinit var pinStorage: PinStorage
    private lateinit var store: Store

    private var mode: String = MODE_UNLOCK
    private var step: Int = STEP_ENTER
    private var firstPin: String = ""
    private val entry = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pinStorage = PinStorage(this)
        store = Store(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_UNLOCK
        savedInstanceState?.let {
            step = it.getInt(KEY_STEP, STEP_ENTER)
            firstPin = it.getString(KEY_FIRST_PIN, "") ?: ""
            entry.append(it.getString(KEY_ENTRY, "") ?: "")
        }
        binding = ActivityPinLockBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val digits = mapOf(
            binding.key1 to "1",
            binding.key2 to "2",
            binding.key3 to "3",
            binding.key4 to "4",
            binding.key5 to "5",
            binding.key6 to "6",
            binding.key7 to "7",
            binding.key8 to "8",
            binding.key9 to "9",
            binding.key0 to "0",
        )
        for ((button, digit) in digits) button.setOnClickListener { appendDigit(digit) }
        binding.keyDelete.setOnClickListener { deleteDigit() }
        binding.keyClear.setOnClickListener { clearEntry() }
        binding.forgotPin.setOnClickListener { askForgotPin() }
        binding.forgotPin.visibility = if (mode == MODE_UNLOCK) View.VISIBLE else View.GONE
        showStep()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_STEP, step)
        outState.putString(KEY_FIRST_PIN, firstPin)
        outState.putString(KEY_ENTRY, entry.toString())
    }

    private fun showStep() {
        when (mode) {
            MODE_SET -> {
                binding.pinTitle.setText(R.string.pin_title_set)
                binding.pinSubtitle.setText(
                    if (step == STEP_CONFIRM) R.string.pin_subtitle_confirm else R.string.pin_subtitle_set,
                )
            }
            MODE_CHANGE -> {
                binding.pinTitle.setText(R.string.pin_title_change)
                binding.pinSubtitle.setText(
                    when (step) {
                        STEP_CURRENT -> R.string.pin_subtitle_current
                        STEP_CONFIRM -> R.string.pin_subtitle_confirm
                        else -> R.string.pin_subtitle_new
                    },
                )
            }
            else -> {
                binding.pinTitle.setText(R.string.pin_title_unlock)
                binding.pinSubtitle.setText(R.string.pin_subtitle_unlock)
            }
        }
        updateDots()
    }

    private fun appendDigit(digit: String) {
        if (entry.length >= 4) return
        binding.pinStatus.text = ""
        entry.append(digit)
        updateDots()
        if (entry.length == 4) onPinComplete(entry.toString())
    }

    private fun deleteDigit() {
        if (entry.isNotEmpty()) {
            entry.deleteCharAt(entry.length - 1)
            updateDots()
        }
    }

    private fun clearEntry() {
        entry.clear()
        updateDots()
    }

    private fun updateDots() {
        val dots = listOf(binding.dot0, binding.dot1, binding.dot2, binding.dot3)
        for (i in dots.indices) dots[i].text = if (i < entry.length) "●" else "○"
    }

    /** Called with exactly 4 digits, whatever the mode and step. */
    private fun onPinComplete(pin: String) {
        when (mode) {
            MODE_SET -> when (step) {
                STEP_ENTER -> {
                    firstPin = pin
                    step = STEP_CONFIRM
                    clearEntry()
                    showStep()
                }
                else -> {
                    if (pin == firstPin) {
                        pinStorage.setPin(pin)
                        setResult(RESULT_OK)
                        finish()
                    } else {
                        binding.pinStatus.setText(R.string.pin_mismatch)
                        firstPin = ""
                        step = STEP_ENTER
                        clearEntry()
                        showStep()
                    }
                }
            }
            MODE_CHANGE -> when (step) {
                STEP_CURRENT -> {
                    if (pinStorage.verify(pin)) {
                        step = STEP_ENTER
                        clearEntry()
                        showStep()
                    } else {
                        binding.pinStatus.setText(R.string.pin_wrong)
                        clearEntry()
                    }
                }
                STEP_ENTER -> {
                    firstPin = pin
                    step = STEP_CONFIRM
                    clearEntry()
                    showStep()
                }
                else -> {
                    if (pin == firstPin) {
                        pinStorage.setPin(pin)
                        setResult(RESULT_OK)
                        finish()
                    } else {
                        binding.pinStatus.setText(R.string.pin_mismatch)
                        firstPin = ""
                        step = STEP_ENTER
                        clearEntry()
                        showStep()
                    }
                }
            }
            else -> {
                if (pinStorage.verify(pin)) {
                    setResult(RESULT_OK)
                    finish()
                } else {
                    binding.pinStatus.setText(R.string.pin_wrong)
                    clearEntry()
                }
            }
        }
    }

    /**
     * Forgetting the PIN is not a way past the lock: it signs the parent out of every
     * server and erases the PIN, so the only way back in is signing in again with the
     * parent account email and password, then setting a new PIN.
     */
    private fun askForgotPin() {
        AlertDialog.Builder(this)
            .setTitle(R.string.pin_forgot_title)
            .setMessage(R.string.pin_forgot_message)
            .setPositiveButton(R.string.pin_forgot_confirm) { _, _ ->
                store.signOutAll()
                pinStorage.clear()
                val intent = Intent(this, LoginActivity::class.java)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                startActivity(intent)
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_SET = "set"
        const val MODE_UNLOCK = "unlock"
        const val MODE_CHANGE = "change"

        private const val STEP_ENTER = 0
        private const val STEP_CONFIRM = 1
        private const val STEP_CURRENT = 2

        private const val KEY_STEP = "step"
        private const val KEY_FIRST_PIN = "firstPin"
        private const val KEY_ENTRY = "entry"
    }
}
