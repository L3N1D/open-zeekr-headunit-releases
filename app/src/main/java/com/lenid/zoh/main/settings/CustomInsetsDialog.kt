package com.lenid.zoh.main.settings

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.graphics.Insets
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.lenid.zoh.R

internal object CustomInsetsDialog {
    fun show(
        context: Context,
        initial: Insets,
        onPreview: (Insets) -> Unit,
        onSave: (Insets) -> Unit,
        afterSave: () -> Unit,
        onCancel: () -> Unit
    ) {
        val content = LayoutInflater.from(context).inflate(R.layout.dialog_custom_insets, null)
        val left = content.findViewById<EditText>(R.id.input_left)
        val top = content.findViewById<EditText>(R.id.input_top)
        val right = content.findViewById<EditText>(R.id.input_right)
        val bottom = content.findViewById<EditText>(R.id.input_bottom)

        fun value(input: EditText) = input.text.toString().toIntOrNull() ?: 0
        fun insets() = Insets.of(value(left), value(top), value(right), value(bottom))
        val focusListener = View.OnFocusChangeListener { _, focused -> if (!focused) onPreview(insets()) }
        fun bind(input: EditText, initialValue: Int, minus: Int, plus: Int) {
            input.setText(initialValue.toString())
            input.onFocusChangeListener = focusListener
            fun adjust(delta: Int) {
                input.setText((value(input) + delta).coerceAtLeast(0).toString())
                onPreview(insets())
            }
            content.findViewById<View>(minus).setOnClickListener { adjust(-10) }
            content.findViewById<View>(plus).setOnClickListener { adjust(10) }
        }

        bind(left, initial.left, R.id.btn_left_minus, R.id.btn_left_plus)
        bind(top, initial.top, R.id.btn_top_minus, R.id.btn_top_plus)
        bind(right, initial.right, R.id.btn_right_minus, R.id.btn_right_plus)
        bind(bottom, initial.bottom, R.id.btn_bottom_minus, R.id.btn_bottom_plus)

        val dialog = MaterialAlertDialogBuilder(context, R.style.DarkAlertDialog)
            .setTitle(R.string.custom_insets)
            .setView(content)
            .setPositiveButton(android.R.string.ok) { dialog, _ ->
                onSave(insets())
                dialog.dismiss()
                afterSave()
            }
            .setNegativeButton(android.R.string.cancel) { dialog, _ ->
                onCancel()
                dialog.dismiss()
            }
            .setOnDismissListener {
                val keyboard = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                keyboard?.hideSoftInputFromWindow(left.windowToken, 0)
            }
            .create()
        dialog.window?.clearFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        )
        dialog.show()
    }
}
