package sushi.hardcore.droidfs

import android.content.Context
import android.content.SharedPreferences
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText

/**
 * Simple per-format "Open with" editor.
 *
 * Tap a format row to choose: built-in viewer, external chooser, a specific
 * installed app, or delete the rule.
 */
object FileOpenRulesDialog {
    private val commonExtensions = listOf(
        "pdf", "png", "jpg", "jpeg", "webp",
        "mp4", "mkv", "webm", "mp3", "m4a",
        "txt", "md", "json", "docx", "xlsx", "pptx",
    )

    fun show(
        context: Context,
        prefs: SharedPreferences,
        onRulesChanged: () -> Unit = {},
    ) {
        val dialog = BottomSheetDialog(context)
        val root = LayoutInflater.from(context)
            .inflate(R.layout.sheet_file_open_rules, null, false)
        dialog.setContentView(root)

        val rulesContainer = root.findViewById<LinearLayout>(R.id.rules_list_container)
        val inputExtensions = root.findViewById<TextInputEditText>(R.id.input_extensions)
        val btnAddRule = root.findViewById<MaterialButton>(R.id.btn_add_rule)
        val btnDone = root.findViewById<MaterialButton>(R.id.btn_rules_done)

        var renderRules: (() -> Unit)? = null
        var showAppChooser: ((String) -> Unit)? = null
        var confirmDelete: ((String) -> Unit)? = null
        var showModeChooser: ((String) -> Unit)? = null

        showAppChooser = { extension ->
            val apps = ExternalAppCatalog.queryAppsForExtension(context, extension)
            if (apps.isEmpty()) {
                Toast.makeText(context, R.string.file_rule_no_apps, Toast.LENGTH_SHORT).show()
            } else {
                val labels = apps.map { it.label }.toTypedArray()
                MaterialAlertDialogBuilder(context)
                    .setTitle(context.getString(R.string.file_rule_apps_title, extension))
                    .setItems(labels) { _, which ->
                        FileOpenRules.setRule(
                            prefs,
                            extension,
                            FileOpenRules.OpenAction.EXTERNAL,
                            apps[which].packageName,
                        )
                        renderRules?.invoke()
                        onRulesChanged()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }

        confirmDelete = { extension ->
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.file_rule_delete)
                .setMessage(context.getString(R.string.file_rule_delete_message, extension))
                .setPositiveButton(R.string.remove) { _, _ ->
                    FileOpenRules.removeRule(prefs, extension)
                    renderRules?.invoke()
                    onRulesChanged()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        showModeChooser = { extension ->
            val rule = FileOpenRules.getRule(prefs, extension)
            val labels = arrayOf(
                context.getString(R.string.file_rule_mode_internal),
                context.getString(R.string.file_rule_mode_external),
                context.getString(R.string.file_rule_mode_choose_app),
            )
            val checked = when {
                rule.action == FileOpenRules.OpenAction.INTERNAL -> 0
                rule.action == FileOpenRules.OpenAction.EXTERNAL &&
                    rule.packageName != null -> 2
                rule.action == FileOpenRules.OpenAction.EXTERNAL -> 1
                else -> -1
            }
            val builder = MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.file_rule_mode_title, extension))
                .setSingleChoiceItems(labels, checked) { modeDialog, which ->
                    when (which) {
                        0 -> {
                            FileOpenRules.setRule(
                                prefs,
                                extension,
                                FileOpenRules.OpenAction.INTERNAL,
                            )
                            modeDialog.dismiss()
                            renderRules?.invoke()
                            onRulesChanged()
                        }
                        1 -> {
                            FileOpenRules.setRule(
                                prefs,
                                extension,
                                FileOpenRules.OpenAction.EXTERNAL,
                            )
                            modeDialog.dismiss()
                            renderRules?.invoke()
                            onRulesChanged()
                        }
                        2 -> {
                            modeDialog.dismiss()
                            showAppChooser?.invoke(extension)
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)

            if (rule.action != FileOpenRules.OpenAction.ASK) {
                builder.setNeutralButton(R.string.file_rule_delete) { _, _ ->
                    confirmDelete?.invoke(extension)
                }
            }
            builder.show()
        }

        renderRules = {
            rulesContainer.removeAllViews()
            val rules = FileOpenRules.getAllRules(prefs)
            val packages = FileOpenRules.getAllPackages(prefs)
            val extensions = (commonExtensions + rules.keys + packages.keys).distinct()
            val inflater = LayoutInflater.from(context)

            for (extension in extensions) {
                val rule = rules[extension] ?: FileOpenRules.OpenAction.ASK
                val packageName = if (rule == FileOpenRules.OpenAction.EXTERNAL) {
                    packages[extension]
                } else {
                    null
                }
                val row = inflater.inflate(
                    R.layout.item_file_open_rule,
                    rulesContainer,
                    false,
                )
                row.findViewById<TextView>(R.id.text_rule_extension).text = ".$extension"
                row.findViewById<TextView>(R.id.text_rule_action).text =
                    FileOpenRules.actionLabel(context, rule, packageName)
                row.setOnClickListener { showModeChooser?.invoke(extension) }
                rulesContainer.addView(row)
            }
        }

        btnAddRule.setOnClickListener {
            val extensions = FileOpenRules.parseExtensions(
                inputExtensions.text?.toString().orEmpty()
            )
            if (extensions.isEmpty()) {
                Toast.makeText(context, R.string.file_rule_enter_ext_hint, Toast.LENGTH_SHORT)
                    .show()
                return@setOnClickListener
            }
            inputExtensions.setText("")
            showModeChooser?.invoke(extensions.first())
        }

        btnDone.setOnClickListener { dialog.dismiss() }

        renderRules?.invoke()
        dialog.show()
    }
}
