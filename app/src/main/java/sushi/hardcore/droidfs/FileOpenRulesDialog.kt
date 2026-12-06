package sushi.hardcore.droidfs

import android.content.Context
import android.content.SharedPreferences
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.textfield.TextInputEditText

/**
 * Interactive BottomSheet for managing per-extension file opening rules
 * (e.g. pdf -> always external, png/jpg -> always internal).
 */
object FileOpenRulesDialog {

    fun show(
        context: Context,
        prefs: SharedPreferences,
        onRulesChanged: () -> Unit = {},
    ) {
        val dialog = BottomSheetDialog(context)
        val root = LayoutInflater.from(context).inflate(R.layout.sheet_file_open_rules, null, false)
        dialog.setContentView(root)

        val rulesContainer = root.findViewById<LinearLayout>(R.id.rules_list_container)
        val emptyText = root.findViewById<TextView>(R.id.text_no_rules)
        val inputExtensions = root.findViewById<TextInputEditText>(R.id.input_extensions)
        val actionGroup = root.findViewById<RadioGroup>(R.id.radio_group_rule_action)
        val btnAddRule = root.findViewById<MaterialButton>(R.id.btn_add_rule)
        val btnDone = root.findViewById<MaterialButton>(R.id.btn_rules_done)

        val chipPresetPdf = root.findViewById<Chip>(R.id.chip_preset_pdf_ext)
        val chipPresetImages = root.findViewById<Chip>(R.id.chip_preset_img_int)
        val chipPresetOffice = root.findViewById<Chip>(R.id.chip_preset_office_ext)

        fun renderRules() {
            rulesContainer.removeAllViews()
            val rules = FileOpenRules.getAllRules(prefs)
            emptyText.visibility = if (rules.isEmpty()) View.VISIBLE else View.GONE

            val inflater = LayoutInflater.from(context)
            rules.forEach { (ext, action) ->
                val row = inflater.inflate(R.layout.item_file_open_rule, rulesContainer, false)
                val extBadge = row.findViewById<TextView>(R.id.text_rule_extension)
                val actionLabel = row.findViewById<TextView>(R.id.text_rule_action)
                val btnToggle = row.findViewById<MaterialButton>(R.id.btn_toggle_rule)
                val btnDelete = row.findViewById<ImageButton>(R.id.btn_delete_rule)

                extBadge.text = ".$ext"
                actionLabel.text = FileOpenRules.actionLabel(context, action)
                btnToggle.setText(
                    if (action == FileOpenRules.OpenAction.EXTERNAL) {
                        R.string.file_rule_switch_internal
                    } else {
                        R.string.file_rule_switch_external
                    }
                )

                btnToggle.setOnClickListener {
                    val next = if (action == FileOpenRules.OpenAction.EXTERNAL) {
                        FileOpenRules.OpenAction.INTERNAL
                    } else {
                        FileOpenRules.OpenAction.EXTERNAL
                    }
                    FileOpenRules.setRule(prefs, ext, next)
                    renderRules()
                    onRulesChanged()
                }

                btnDelete.setOnClickListener {
                    FileOpenRules.removeRule(prefs, ext)
                    renderRules()
                    onRulesChanged()
                }

                rulesContainer.addView(row)
            }
        }

        btnAddRule.setOnClickListener {
            val raw = inputExtensions.text?.toString().orEmpty()
            val exts = FileOpenRules.parseExtensions(raw)
            if (exts.isEmpty()) {
                Toast.makeText(context, R.string.file_rule_enter_ext_hint, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val selectedAction = when (actionGroup.checkedRadioButtonId) {
                R.id.radio_rule_internal -> FileOpenRules.OpenAction.INTERNAL
                else -> FileOpenRules.OpenAction.EXTERNAL
            }
            exts.forEach { ext -> FileOpenRules.setRule(prefs, ext, selectedAction) }
            inputExtensions.setText("")
            renderRules()
            onRulesChanged()
        }

        chipPresetPdf.setOnClickListener {
            FileOpenRules.setRule(prefs, "pdf", FileOpenRules.OpenAction.EXTERNAL)
            renderRules()
            onRulesChanged()
        }
        chipPresetImages.setOnClickListener {
            listOf("png", "jpg", "jpeg", "webp").forEach {
                FileOpenRules.setRule(prefs, it, FileOpenRules.OpenAction.INTERNAL)
            }
            renderRules()
            onRulesChanged()
        }
        chipPresetOffice.setOnClickListener {
            listOf("docx", "xlsx", "pptx").forEach {
                FileOpenRules.setRule(prefs, it, FileOpenRules.OpenAction.EXTERNAL)
            }
            renderRules()
            onRulesChanged()
        }

        btnDone.setOnClickListener { dialog.dismiss() }

        renderRules()
        dialog.show()
    }
}
