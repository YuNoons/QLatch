package sushi.hardcore.droidfs.explorers

import android.content.SharedPreferences
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import sushi.hardcore.droidfs.Constants
import sushi.hardcore.droidfs.R

/**
 * Single declarative registry for all modular explorer bottom-bar actions.
 *
 * To add a new action in the future:
 * 1. Add an [ExplorerActionSpec] entry to [ALL_ACTIONS].
 * 2. Handle its [ExplorerActionSpec.id] in [ExplorerActivity.executeModularAction].
 * The button automatically appears in the action bar configurator and can be toggled/reordered.
 */
object ExplorerActionRegistry {

    const val ACTION_ADD = "add"
    const val ACTION_NEW_FOLDER = "new_folder"
    const val ACTION_NEW_FILE = "new_file"
    const val ACTION_IMPORT_FILES = "import_files"
    const val ACTION_IMPORT_FOLDER = "import_folder"
    const val ACTION_OPEN_EXTERNAL = "open_external"
    const val ACTION_COPY = "copy"
    const val ACTION_MOVE = "move"
    const val ACTION_EXPORT = "export"
    const val ACTION_EXPORT_VOLUME = "export_volume"
    const val ACTION_SHARE = "share"
    const val ACTION_DELETE = "delete"
    const val ACTION_SORT = "sort"
    const val ACTION_QUICK_LOCK = "quick_lock"

    data class ExplorerActionSpec(
        val id: String,
        @StringRes val titleRes: Int,
        @DrawableRes val iconRes: Int,
        val defaultEnabled: Boolean,
        val requiresSelection: Boolean = false,
        val requiresSingleFile: Boolean = false,
        val isDestructive: Boolean = false,
    )

    data class ConfiguredAction(
        val spec: ExplorerActionSpec,
        var enabled: Boolean,
    )

    val ALL_ACTIONS: List<ExplorerActionSpec> = listOf(
        ExplorerActionSpec(
            id = ACTION_ADD,
            titleRes = R.string.action_bar_add,
            iconRes = R.drawable.icon_add,
            defaultEnabled = true,
        ),
        ExplorerActionSpec(
            id = ACTION_NEW_FOLDER,
            titleRes = R.string.action_bar_folder,
            iconRes = R.drawable.icon_create_new_folder,
            defaultEnabled = true,
        ),
        ExplorerActionSpec(
            id = ACTION_OPEN_EXTERNAL,
            titleRes = R.string.action_bar_open_ext,
            iconRes = R.drawable.icon_open_in_new,
            defaultEnabled = true,
            requiresSelection = true,
            requiresSingleFile = true,
        ),
        ExplorerActionSpec(
            id = ACTION_QUICK_LOCK,
            titleRes = R.string.action_bar_lock,
            iconRes = R.drawable.icon_lock,
            defaultEnabled = true,
            isDestructive = true,
        ),
        ExplorerActionSpec(
            id = ACTION_IMPORT_FILES,
            titleRes = R.string.action_bar_import,
            iconRes = R.drawable.icon_encrypt,
            defaultEnabled = false,
        ),
        ExplorerActionSpec(
            id = ACTION_IMPORT_FOLDER,
            titleRes = R.string.action_bar_import_folder,
            iconRes = R.drawable.icon_import_folder,
            defaultEnabled = false,
        ),
        ExplorerActionSpec(
            id = ACTION_NEW_FILE,
            titleRes = R.string.action_bar_new_file,
            iconRes = R.drawable.icon_file_unknown,
            defaultEnabled = false,
        ),
        ExplorerActionSpec(
            id = ACTION_COPY,
            titleRes = R.string.copy_menu_title,
            iconRes = R.drawable.icon_copy,
            defaultEnabled = false,
            requiresSelection = true,
        ),
        ExplorerActionSpec(
            id = ACTION_MOVE,
            titleRes = R.string.cut,
            iconRes = R.drawable.icon_cut,
            defaultEnabled = false,
            requiresSelection = true,
        ),
        ExplorerActionSpec(
            id = ACTION_EXPORT,
            titleRes = R.string.action_bar_export,
            iconRes = R.drawable.icon_lock_open,
            // decrypting is an unsafe feature: opt-in like every other unsafe action
            defaultEnabled = false,
            requiresSelection = true,
        ),
        ExplorerActionSpec(
            id = ACTION_EXPORT_VOLUME,
            titleRes = R.string.action_bar_export_volume,
            iconRes = R.drawable.icon_lock_open,
            defaultEnabled = false,
        ),
        ExplorerActionSpec(
            id = ACTION_SHARE,
            titleRes = R.string.share,
            iconRes = R.drawable.icon_share,
            defaultEnabled = false,
            requiresSelection = true,
        ),
        ExplorerActionSpec(
            id = ACTION_DELETE,
            titleRes = R.string.remove,
            iconRes = R.drawable.icon_delete,
            defaultEnabled = false,
            requiresSelection = true,
            isDestructive = true,
        ),
        ExplorerActionSpec(
            id = ACTION_SORT,
            titleRes = R.string.sort_by,
            iconRes = R.drawable.icon_sort,
            defaultEnabled = false,
        ),
    )

    private val byId: Map<String, ExplorerActionSpec> = ALL_ACTIONS.associateBy { it.id }

    fun loadConfiguration(prefs: SharedPreferences): MutableList<ConfiguredAction> {
        val raw = prefs.getString(Constants.PREF_EXPLORER_ACTION_BAR, null)
        if (raw.isNullOrBlank()) {
            return ALL_ACTIONS.map { ConfiguredAction(it, it.defaultEnabled) }.toMutableList()
        }
        val configured = mutableListOf<ConfiguredAction>()
        val seenIds = mutableSetOf<String>()
        raw.split(';').forEach { token ->
            val parts = token.split('=', limit = 2)
            if (parts.size == 2) {
                val spec = byId[parts[0]]
                if (spec != null && seenIds.add(spec.id)) {
                    configured.add(ConfiguredAction(spec, parts[1] == "1"))
                }
            }
        }
        // Append any newly registered actions not yet present in saved prefs
        ALL_ACTIONS.forEach { spec ->
            if (seenIds.add(spec.id)) {
                configured.add(ConfiguredAction(spec, spec.defaultEnabled))
            }
        }
        return configured
    }

    fun saveConfiguration(prefs: SharedPreferences, items: List<ConfiguredAction>) {
        val encoded = items.joinToString(";") { "${it.spec.id}=${if (it.enabled) "1" else "0"}" }
        prefs.edit().putString(Constants.PREF_EXPLORER_ACTION_BAR, encoded).apply()
    }

    fun resetToDefault(prefs: SharedPreferences): MutableList<ConfiguredAction> {
        prefs.edit().remove(Constants.PREF_EXPLORER_ACTION_BAR).apply()
        return ALL_ACTIONS.map { ConfiguredAction(it, it.defaultEnabled) }.toMutableList()
    }
}
