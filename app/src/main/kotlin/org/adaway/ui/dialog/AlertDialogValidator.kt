package org.adaway.ui.dialog

import android.content.DialogInterface
import android.text.Editable
import android.text.TextWatcher
import androidx.appcompat.app.AlertDialog
import androidx.arch.core.util.Function

/**
 * Validates an alert dialog field and enables the positive button for valid input.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
open class AlertDialogValidator(
    dialog: AlertDialog,
    private val validator: Function<String, Boolean>,
    initialState: Boolean,
) : TextWatcher {
    private val button = dialog.getButton(DialogInterface.BUTTON_POSITIVE)

    init {
        button.isEnabled = initialState
    }

    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

    override fun afterTextChanged(s: Editable?) {
        button.isEnabled = s != null && validator.apply(s.toString()) == true
    }
}
