package sushi.hardcore.droidfs

import android.net.Uri

object Constants {
    const val VOLUME_DATABASE_NAME = "SavedVolumes"
    const val CRYFS_LOCAL_STATE_DIR = "cryfsLocalState"
    const val SORT_ORDER_KEY = "sort_order"
    val FAKE_URI: Uri = Uri.parse("fakeuri://qlatch")
    const val WIPE_PASSES = 2
    const val CREATE_MODE = 384 // 0600
    const val IO_BUFF_SIZE = 16384
    const val SLIDESHOW_DELAY: Long = 4000
    const val DEFAULT_THEME_VALUE = "dark_green"
    const val DEFAULT_VOLUME_KEY = "default_volume"
    const val PIN_PASSWORDS_KEY = "pin_passwords"

    // External app opening & file rules
    const val PREF_SHOW_EXTERNAL_OPEN_WARNING = "show_external_open_warning"
    const val PREF_FILE_OPEN_RULES = "file_open_rules_map"
    const val PREF_FILE_OPEN_PACKAGES = "file_open_packages_map"
    const val PREF_FILE_OPEN_CATEGORY_RULES = "file_open_category_rules"
    const val PREF_FILE_OPEN_CATEGORY_PACKAGES = "file_open_category_packages"
    const val PREF_FILE_OPEN_EXTENSION_CATEGORIES = "file_open_extension_categories"
    const val PREF_EXTERNAL_OPEN_BROWSE_SIBLINGS = "external_open_browse_siblings"

    // Appearance & theme customization
    const val PREF_THEME_MODE = "theme_mode"
    const val PREF_ACCENT_COLOR = "color"
    const val PREF_CUSTOM_ACCENT_HEX = "custom_accent_hex"

    // Modular explorer action bar
    const val PREF_EXPLORER_ACTION_BAR = "explorer_action_bar_config"
}