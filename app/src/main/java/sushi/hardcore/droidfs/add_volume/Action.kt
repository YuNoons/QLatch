package sushi.hardcore.droidfs.add_volume

import sushi.hardcore.droidfs.R

/**
 * The four explicit actions available from the "+" menu of the main screen.
 * Each action has its own fragment and its own clear name, so the user
 * always knows what will happen.
 */
enum class Action {
    /** Pick an existing encrypted volume. Always saved to the main volume list. */
    SELECT_VOLUME,
    /** Pick any folder: an existing volume, an empty folder (create a volume inside) or a folder with files (encrypt into a new volume). */
    SELECT_FOLDER,
    /** Pick a single file: open its volume or encrypt the file into a new volume. */
    SELECT_FILE,
    /** Create a new hidden volume inside the app's private storage. */
    HIDDEN_VOLUME,
    /** Import an encrypted volume from a ZIP archive. */
    IMPORT_ZIP,
    ;

    fun getStringResId() = when (this) {
        SELECT_VOLUME -> R.string.action_select_volume
        SELECT_FOLDER -> R.string.action_select_folder
        SELECT_FILE -> R.string.action_select_file
        HIDDEN_VOLUME -> R.string.action_hidden_volume
        IMPORT_ZIP -> R.string.action_import_zip
    }

    companion object {
        /**
         * Parses the value stored in [AddVolumeActivity.EXTRA_ACTION].
         * Defaults to [SELECT_VOLUME], which is the safest, most common action.
         */
        fun fromString(value: String?): Action? {
            values().forEach { action ->
                if (action.name == value) return action
            }
            return null
        }
    }
}
