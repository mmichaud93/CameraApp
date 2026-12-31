package com.cameraapp

import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import com.cameraapp.databinding.DialogPresetsBinding
import com.cameraapp.databinding.ItemPresetBinding

/** The list of presets, and the small dialogs that save, rename and delete them. */
class PresetDialogs(
    private val activity: Activity,
    private val presets: PresetList,
    private val current: () -> Settings,
    private val load: (Preset) -> Unit,
    private val changed: () -> Unit,
) {
    private var open: AlertDialog? = null

    fun showList() {
        open?.dismiss()
        val ui = DialogPresetsBinding.inflate(activity.layoutInflater)
        open = AlertDialog.Builder(activity)
            .setTitle(R.string.presets)
            .setView(ui.root)
            .setNegativeButton(R.string.close, null)
            .setPositiveButton(R.string.save_current) { _, _ -> askName(null) }
            .show()
        if (presets.all.isEmpty()) activity.layoutInflater.inflate(R.layout.item_preset_header, ui.rows, true)
        for (preset in presets.all) ui.addRow(preset)
    }

    /** Closes any dialog, as Android wants before the screen goes away. */
    fun close() {
        open?.dismiss()
        open = null
    }

    private fun DialogPresetsBinding.addRow(preset: Preset) {
        val row = ItemPresetBinding.inflate(activity.layoutInflater, rows, true)
        row.name.text = preset.name
        row.name.setTextColor(
            activity.getColor(if (preset.settings.matches(current())) R.color.accent else android.R.color.white),
        )
        row.summary.text = preset.settings.summary()
        row.root.setOnClickListener { close(); load(preset) }
        row.edit.setOnClickListener { showMenu(row.edit, preset) }
    }

    private fun showMenu(from: View, preset: Preset) {
        PopupMenu(activity, from, Gravity.END).apply {
            menu.add(R.string.update_preset).setOnMenuItemClickListener {
                presets.save(preset.name, current())
                refresh()
            }
            menu.add(R.string.rename).setOnMenuItemClickListener { askName(preset); true }
            menu.add(R.string.delete).setOnMenuItemClickListener { askToDelete(preset); true }
        }.show()
    }

    private fun refresh(): Boolean {
        changed()
        showList()
        return true
    }

    /** Asks for a name: to save the settings in use, or to rename [preset]. */
    private fun askName(preset: Preset?) {
        close()
        val box = EditText(activity).apply {
            setHint(R.string.preset_name)
            setText(preset?.name.orEmpty())
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(InputFilter.LengthFilter(40))
            setSingleLine()
            // Keep the keyboard from filling the screen in landscape.
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val gap = (20 * activity.resources.displayMetrics.density).toInt()
        val heading = TextView(activity).apply {
            setText(if (preset == null) R.string.save_new_preset else R.string.rename)
            setTextColor(activity.getColor(android.R.color.white))
            textSize = 18f
        }
        val cancel = barButton(android.R.string.cancel)
        val save = barButton(R.string.save)
        // The buttons share the heading's row, as a row of their own would squash the box over the
        // keyboard in landscape.
        val top = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(heading, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(cancel)
            addView(save)
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(gap, gap / 5, gap / 2, gap / 2)
            addView(top)
            addView(box, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, gap * 12 / 5))
        }
        val dialog = AlertDialog.Builder(activity)
            .setView(content)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        open = dialog
        box.requestFocus()
        box.setOnEditorActionListener { _, _, _ -> save.performClick() }
        cancel.setOnClickListener { close() }
        save.setOnClickListener {
            val name = box.text.toString().trim()
            val taken = presets.find(name)
            when {
                name.isEmpty() -> box.error = activity.getString(R.string.name_needed)
                preset != null && taken != null && taken != preset ->
                    box.error = activity.getString(R.string.name_taken)
                preset != null -> { presets.rename(preset, name); refresh() }
                taken != null -> askToReplace(taken)
                else -> save(name)
            }
        }
    }

    private fun barButton(words: Int) = Button(activity, null, 0, R.style.BarButton).apply {
        setText(words)
        setTextColor(activity.getColor(R.color.accent))
    }

    private fun save(name: String) {
        presets.save(name, current())
        close()
        changed()
    }

    private fun askToReplace(old: Preset) = confirm(R.string.replace_preset, old, R.string.replace) { save(old.name) }

    private fun askToDelete(preset: Preset) =
        confirm(R.string.delete_preset, preset, R.string.delete) { presets.delete(preset); refresh() }

    private fun confirm(question: Int, preset: Preset, yes: Int, then: () -> Unit) {
        close()
        open = AlertDialog.Builder(activity)
            .setMessage(activity.getString(question, preset.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(yes) { _, _ -> then() }
            .show()
    }
}
