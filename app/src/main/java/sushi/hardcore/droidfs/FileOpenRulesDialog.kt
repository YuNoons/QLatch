package sushi.hardcore.droidfs

import android.content.Context
import android.content.SharedPreferences
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Two-level "Open with" editor:
 * - a category rule (for example, all images);
 * - individual extension overrides inside the category.
 *
 * Extension rules are stored separately and are never cleared when the
 * category rule changes.
 */
object FileOpenRulesDialog {
    fun show(
        context: Context,
        prefs: SharedPreferences,
        onRulesChanged: () -> Unit = {},
    ) {
        val dialog = BottomSheetDialog(context)
        val root = LayoutInflater.from(context)
            .inflate(R.layout.sheet_file_open_rules, null, false)
        dialog.setContentView(root)
        Sheet(context, prefs, dialog, root, onRulesChanged).renderCategories()
        dialog.show()
    }

    private class Sheet(
        private val context: Context,
        private val prefs: SharedPreferences,
        private val dialog: BottomSheetDialog,
        root: View,
        private val onRulesChanged: () -> Unit,
    ) {
        private val categoriesContainer =
            root.findViewById<LinearLayout>(R.id.categories_list_container)
        private val expandedCategories = FileOpenRules.Category.entries
            .filter { category ->
                FileOpenRules.getExtensionsForCategory(prefs, category).any { extension ->
                    FileOpenRules.getRule(prefs, extension).action != FileOpenRules.OpenAction.ASK
                }
            }
            .mapTo(mutableSetOf()) { it.key }
        private val inflater = LayoutInflater.from(context)

        init {
            root.findViewById<MaterialButton>(R.id.btn_rules_done)
                .setOnClickListener { dialog.dismiss() }
        }

        fun renderCategories() {
            categoriesContainer.removeAllViews()
            for (category in FileOpenRules.Category.entries) {
                val card = inflater.inflate(
                    R.layout.item_file_open_category,
                    categoriesContainer,
                    false,
                )
                val header = card.findViewById<View>(R.id.category_header)
                val extensionsContainer =
                    card.findViewById<LinearLayout>(R.id.category_extensions_container)
                val addButton =
                    card.findViewById<MaterialButton>(R.id.btn_add_category_extension)
                val arrow = card.findViewById<ImageView>(R.id.image_expand_category)
                val categoryLabel = context.getString(category.labelRes)

                card.findViewById<TextView>(R.id.text_category_name).text = categoryLabel
                card.findViewById<TextView>(R.id.text_category_rule).text =
                    categoryRuleText(category)
                header.setOnClickListener { showCategoryMode(category) }

                val expanded = category.key in expandedCategories
                extensionsContainer.isVisible = expanded
                addButton.isVisible = expanded
                arrow.rotation = if (expanded) 90f else 0f
                arrow.contentDescription = context.getString(
                    if (expanded) R.string.file_rule_collapse else R.string.file_rule_expand
                )
                arrow.setOnClickListener {
                    val nowExpanded = category.key !in expandedCategories
                    if (nowExpanded) {
                        expandedCategories.add(category.key)
                    } else {
                        expandedCategories.remove(category.key)
                    }
                    extensionsContainer.isVisible = nowExpanded
                    addButton.isVisible = nowExpanded
                    arrow.animate()
                        .rotation(if (nowExpanded) 90f else 0f)
                        .setDuration(150)
                        .start()
                    arrow.contentDescription = context.getString(
                        if (nowExpanded) R.string.file_rule_collapse else R.string.file_rule_expand
                    )
                }

                for (extension in FileOpenRules.getExtensionsForCategory(prefs, category)) {
                    extensionsContainer.addView(extensionRow(category, extension))
                }
                addButton.setOnClickListener { showAddExtension(category) }
                categoriesContainer.addView(card)
            }
        }

        private fun categoryRuleText(category: FileOpenRules.Category): String {
            val rule = FileOpenRules.getCategoryRule(prefs, category)
            return if (rule.action == FileOpenRules.OpenAction.ASK ||
                rule.action == FileOpenRules.OpenAction.INTERNAL
            ) {
                context.getString(R.string.file_rule_category_builtin)
            } else {
                FileOpenRules.actionLabel(context, rule.action, rule.packageName)
            }
        }

        private fun extensionRow(
            category: FileOpenRules.Category,
            extension: String,
        ): View {
            val row = inflater.inflate(
                R.layout.item_file_open_rule,
                categoriesContainer,
                false,
            )
            val override = FileOpenRules.getRule(prefs, extension)
            val hasOverride = override.action != FileOpenRules.OpenAction.ASK
            row.findViewById<TextView>(R.id.text_rule_extension).text = ".$extension"
            row.findViewById<TextView>(R.id.text_rule_action).text = if (hasOverride) {
                context.getString(
                    R.string.file_rule_override_prefix,
                    FileOpenRules.actionLabel(context, override.action, override.packageName),
                )
            } else {
                context.getString(R.string.file_rule_inherit_category)
            }
            val reset = row.findViewById<MaterialButton>(R.id.btn_reset_rule)
            reset.isVisible = hasOverride
            reset.setOnClickListener {
                FileOpenRules.removeRule(prefs, extension)
                renderCategories()
                onRulesChanged()
            }
            row.setOnClickListener { showExtensionMode(category, extension) }
            return row
        }

        private fun showCategoryMode(category: FileOpenRules.Category) {
            val label = context.getString(category.labelRes)
            val rule = FileOpenRules.getCategoryRule(prefs, category)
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
                else -> 0
            }
            val builder = MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.file_rule_category_rule_title, label))
                .setSingleChoiceItems(labels, checked) { modeDialog, which ->
                    when (which) {
                        0 -> {
                            modeDialog.dismiss()
                            applyCategoryRule(
                                category,
                                FileOpenRules.OpenAction.INTERNAL,
                            )
                        }
                        1 -> {
                            modeDialog.dismiss()
                            applyCategoryRule(
                                category,
                                FileOpenRules.OpenAction.EXTERNAL,
                            )
                        }
                        2 -> {
                            modeDialog.dismiss()
                            chooseCategoryApp(category)
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)

            if (rule.action != FileOpenRules.OpenAction.ASK) {
                builder.setNeutralButton(R.string.file_rule_reset_category) { _, _ ->
                    FileOpenRules.resetCategoryRule(prefs, category)
                    renderCategories()
                    onRulesChanged()
                }
            }
            builder.show()
        }

        private fun chooseCategoryApp(category: FileOpenRules.Category) {
            val extensions = FileOpenRules.getExtensionsForCategory(prefs, category)
            showAppChooser(
                extensions,
                context.getString(
                    R.string.file_rule_category_apps_title,
                    context.getString(category.labelRes),
                ),
            ) { packageName ->
                applyCategoryRule(
                    category,
                    FileOpenRules.OpenAction.EXTERNAL,
                    packageName,
                )
            }
        }

        private fun applyCategoryRule(
            category: FileOpenRules.Category,
            action: FileOpenRules.OpenAction,
            packageName: String? = null,
        ) {
            val overrides = FileOpenRules.countCategoryExtensionOverrides(prefs, category)
            if (overrides == 0) {
                commitCategoryRule(category, action, packageName)
                return
            }
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.file_rule_category_overrides_title)
                .setMessage(
                    context.getString(
                        R.string.file_rule_category_overrides_message,
                        overrides,
                    )
                )
                .setPositiveButton(R.string.file_rule_clear_overrides) { _, _ ->
                    FileOpenRules.clearCategoryExtensionOverrides(prefs, category)
                    commitCategoryRule(category, action, packageName)
                }
                .setNegativeButton(R.string.file_rule_keep_overrides) { _, _ ->
                    commitCategoryRule(category, action, packageName)
                }
                .setNeutralButton(R.string.cancel, null)
                .show()
        }

        private fun commitCategoryRule(
            category: FileOpenRules.Category,
            action: FileOpenRules.OpenAction,
            packageName: String?,
        ) {
            FileOpenRules.setCategoryRule(prefs, category, action, packageName)
            renderCategories()
            onRulesChanged()
        }

        private fun showExtensionMode(
            category: FileOpenRules.Category,
            extension: String,
        ) {
            val rule = FileOpenRules.getRule(prefs, extension)
            val labels = arrayOf(
                context.getString(R.string.file_rule_mode_category),
                context.getString(R.string.file_rule_mode_internal),
                context.getString(R.string.file_rule_mode_external),
                context.getString(R.string.file_rule_mode_choose_app),
            )
            val checked = when {
                rule.action == FileOpenRules.OpenAction.ASK -> 0
                rule.action == FileOpenRules.OpenAction.INTERNAL -> 1
                rule.action == FileOpenRules.OpenAction.EXTERNAL &&
                    rule.packageName != null -> 3
                rule.action == FileOpenRules.OpenAction.EXTERNAL -> 2
                else -> 0
            }
            val builder = MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.file_rule_mode_title, extension))
                .setSingleChoiceItems(labels, checked) { modeDialog, which ->
                    when (which) {
                        0 -> FileOpenRules.removeRule(prefs, extension)
                        1 -> FileOpenRules.setRule(
                            prefs,
                            extension,
                            FileOpenRules.OpenAction.INTERNAL,
                        )
                        2 -> FileOpenRules.setRule(
                            prefs,
                            extension,
                            FileOpenRules.OpenAction.EXTERNAL,
                        )
                        3 -> {
                            modeDialog.dismiss()
                            showAppChooser(
                                listOf(extension),
                                context.getString(R.string.file_rule_apps_title, extension),
                            ) { packageName ->
                                FileOpenRules.setRule(
                                    prefs,
                                    extension,
                                    FileOpenRules.OpenAction.EXTERNAL,
                                    packageName,
                                )
                                renderCategories()
                                onRulesChanged()
                            }
                            return@setSingleChoiceItems
                        }
                    }
                    modeDialog.dismiss()
                    renderCategories()
                    onRulesChanged()
                }
                .setNegativeButton(R.string.cancel, null)

            if (rule.action != FileOpenRules.OpenAction.ASK) {
                builder.setNeutralButton(R.string.file_rule_delete) { _, _ ->
                    FileOpenRules.removeRule(prefs, extension)
                    renderCategories()
                    onRulesChanged()
                }
            }
            builder.show()
        }

        private fun showAddExtension(category: FileOpenRules.Category) {
            val view = inflater.inflate(R.layout.dialog_add_extension, null, false)
            val input = view.findViewById<EditText>(R.id.dialog_extension_input)
            val alert = MaterialAlertDialogBuilder(context)
                .setTitle(
                    context.getString(
                        R.string.file_rule_add_extension_title,
                        context.getString(category.labelRes),
                    )
                )
                .setView(view)
                .setPositiveButton(R.string.add, null)
                .setNegativeButton(R.string.cancel, null)
                .create()
            alert.setOnShowListener {
                alert.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val extension = FileOpenRules.parseExtensions(
                        input.text?.toString().orEmpty()
                    ).firstOrNull()
                    if (extension == null) {
                        Toast.makeText(
                            context,
                            R.string.file_rule_enter_ext_hint,
                            Toast.LENGTH_SHORT,
                        ).show()
                        return@setOnClickListener
                    }
                    val existingCategory =
                        FileOpenRules.knownCategoryForExtension(prefs, extension)
                    if (existingCategory != null && existingCategory != category) {
                        Toast.makeText(
                            context,
                            context.getString(
                                R.string.file_rule_extension_exists,
                                context.getString(existingCategory.labelRes),
                            ),
                            Toast.LENGTH_LONG,
                        ).show()
                        return@setOnClickListener
                    }
                    FileOpenRules.addExtensionToCategory(prefs, category, extension)
                    expandedCategories.add(category.key)
                    alert.dismiss()
                    renderCategories()
                    showExtensionMode(category, extension)
                }
            }
            alert.show()
        }

        private fun showAppChooser(
            extensions: List<String>,
            title: String,
            onSelected: (String) -> Unit,
        ) {
            val apps = ExternalAppCatalog.queryAppsForExtensions(context, extensions)
            if (apps.isEmpty()) {
                Toast.makeText(context, R.string.file_rule_no_apps, Toast.LENGTH_SHORT).show()
                return
            }
            val labels = apps.map { it.label }.toTypedArray()
            MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setItems(labels) { _, which ->
                    onSelected(apps[which].packageName)
                    renderCategories()
                    onRulesChanged()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }
}
