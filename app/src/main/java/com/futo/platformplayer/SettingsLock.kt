package com.futo.platformplayer

import android.content.Context
import android.text.InputType
import android.util.AtomicFile
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.futo.platformplayer.activities.MainActivity
import com.futo.platformplayer.logging.Logger
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object SettingsLock {
    private const val SALT_SIZE = 16
    private const val HASH_SIZE = 32
    private const val ITERATIONS = 131_072
    private var activeDialog: AlertDialog? = null

    private fun pinFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "settings-pin"))

    fun requiresUnlock(context: Context) = pinFile(context).baseFile.exists()

    fun reset() {
        activeDialog?.dismiss()
        activeDialog = null
    }

    fun authenticate(activity: MainActivity, description: Int, onSuccess: () -> Unit) {
        val pin = pinInput(activity, R.string.settings_lock_pin)
        showDialog(activity, R.string.settings_lock_auth_title, description, listOf(pin)) {
            val value = pin.text.toString()
            val matches = isValidPin(value) && accessPinFile(activity) {
                val stored = pinFile(activity).readFully()
                stored.size == SALT_SIZE + HASH_SIZE && MessageDigest.isEqual(
                    stored.copyOfRange(SALT_SIZE, stored.size),
                    hashPin(value, stored.copyOfRange(0, SALT_SIZE))
                )
            }
            if (matches) {
                reset()
                onSuccess()
            } else {
                pin.selectAll()
                pin.error = activity.getString(R.string.settings_lock_wrong_pin)
            }
        }
    }

    fun manage(activity: MainActivity) {
        if (requiresUnlock(activity)) {
            authenticate(activity, R.string.settings_lock_auth_manage_description) {
                setPin(activity, replacing = true)
            }
        } else {
            setPin(activity, replacing = false)
        }
    }

    private fun setPin(activity: MainActivity, replacing: Boolean) {
        val pin = pinInput(activity, R.string.settings_lock_new_pin)
        val confirmation = pinInput(activity, R.string.settings_lock_confirm_pin)
        showDialog(
            activity, R.string.settings_lock, R.string.settings_lock_pin_length,
            listOf(pin, confirmation), allowRemoval = replacing
        ) { dialog ->
            val value = pin.text.toString()
            when {
                !isValidPin(value) -> pin.error = activity.getString(R.string.settings_lock_pin_length)
                value != confirmation.text.toString() ->
                    confirmation.error = activity.getString(R.string.settings_lock_pin_mismatch)
                savePin(activity, value) -> dialog.dismiss()
            }
        }
    }

    private fun showDialog(
        activity: MainActivity,
        title: Int,
        message: Int,
        inputs: List<EditText>,
        allowRemoval: Boolean = false,
        onConfirm: (AlertDialog) -> Unit
    ) {
        if (activeDialog != null || activity.isFinishing || activity.isDestroyed)
            return

        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = 24.dp(resources)
            setPadding(padding, 0, padding, 0)
            inputs.forEach { addView(it) }
        }
        val builder = AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setView(fields)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.confirm, null)
        if (allowRemoval)
            builder.setNeutralButton(R.string.settings_lock_remove_pin, null)

        val dialog = builder.create()
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog)
                activeDialog = null
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        inputs.first().requestFocus()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { onConfirm(dialog) }
        if (allowRemoval) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val file = pinFile(activity)
                file.delete()
                if (file.baseFile.exists())
                    UIDialogs.toast(activity, activity.getString(R.string.settings_lock_storage_error))
                else
                    dialog.dismiss()
            }
        }
    }

    private fun pinInput(context: Context, label: Int) = EditText(context).apply {
        setHint(label)
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        isSaveEnabled = false
        importantForAutofill = EditText.IMPORTANT_FOR_AUTOFILL_NO
    }

    private fun isValidPin(pin: String) = pin.length in 4..8 && pin.all { it in '0'..'9' }

    private fun savePin(activity: MainActivity, pin: String) = accessPinFile(activity) {
        val salt = ByteArray(SALT_SIZE)
        SecureRandom().nextBytes(salt)
        val bytes = salt + hashPin(pin, salt)
        val file = pinFile(activity)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
        true
    }

    private inline fun accessPinFile(activity: MainActivity, action: () -> Boolean): Boolean {
        return try {
            action()
        } catch (error: IOException) {
            Logger.e("SettingsLock", "Could not access the PIN file", error)
            UIDialogs.toast(activity, activity.getString(R.string.settings_lock_storage_error))
            false
        }
    }

    private fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val key = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, HASH_SIZE * Byte.SIZE_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(key).encoded
        } finally {
            key.clearPassword()
        }
    }
}
