package sushi.hardcore.droidfs

import android.content.Context
import android.content.SharedPreferences
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Category-based "Open with" settings.
 *
 * The first item is always the built-in QLatch viewer. The remaining items are
 * installed applications that declare support for the category MIME type.
 */
object OpenWithSettingsDialog {
    fun show(context: Context, prefs: SharedPreferences, onChanged: () -> Unit = {}) {
        val categories = OpenWithPreferences.Category.entries
        val labels = categories.map { category ->
            val name = context.getString(category.labelRes)
            "$name — ${OpenWithPreferences.choiceLabel(context, prefs, category)}"
        }.toTypedArray()

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.open_with_title)
            .setMessage(R.string.open_with_dialog_hint)
            .setItems(labels) { dialog, which ->
                dialog.dismiss()
                showCategoryDialog(context, prefs, categories[which], onChanged)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showCategoryDialog(
        context: Context,
        prefs: SharedPreferences,
        category: OpenWithPreferences.Category,
        onChanged: () -> Unit,
    ) {
        val apps = OpenWithPreferences.queryApps(context, category)
        val labels = ArrayList<String>(apps.size + 1)
        labels.add(context.getString(R.string.open_with_builtin))
        labels.addAll(apps.map { it.label })

        val configured = OpenWithPreferences.configuredPackage(context, prefs, category)
        val checked = if (configured == null) {
            0
        } else {
            apps.indexOfFirst { it.packageName == configured }.let { if (it < 0) 0 else it + 1 }
        }

        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(
                context.getString(
                    R.string.open_with_category_title,
                    context.getString(category.labelRes)
                )
            )
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                val value = if (which == 0) {
                    OpenWithPreferences.INTERNAL
                } else {
                    apps[which - 1].packageName
                }
                prefs.edit().putString(category.prefsKey, value).apply()
                onChanged()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)

        if (apps.isEmpty()) {
            builder.setMessage(R.string.open_with_no_apps)
        }
        builder.show()
    }
}
