package sushi.hardcore.droidfs

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Parcel
import android.os.Parcelable

/**
 * Application appearance state supporting Light, Dark (Slate), OLED Black, and System modes
 * combined with preset Material 3 accent overlays, Material You Dynamic Color, or a custom HEX accent.
 */
class Theme(
    var color: String,
    var mode: String,
    var customHex: String = DEFAULT_CUSTOM_HEX,
) : Parcelable {

    val black: Boolean
        get() = mode == MODE_OLED

    constructor(parcel: Parcel) : this(
        parcel.readString() ?: ACCENT_SKY,
        parcel.readString() ?: MODE_DARK,
        parcel.readString() ?: DEFAULT_CUSTOM_HEX,
    )

    fun isLightTheme(context: Context): Boolean {
        return when (mode) {
            MODE_LIGHT -> true
            MODE_SYSTEM -> {
                val nightFlags = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                nightFlags != Configuration.UI_MODE_NIGHT_YES
            }
            else -> false
        }
    }

    fun toBaseThemeResourceId(context: Context): Int {
        if (color == ACCENT_DYNAMIC) {
            return R.style.DynamicColor
        }
        return when (mode) {
            MODE_LIGHT -> R.style.DroidFsTheme_Light
            MODE_OLED -> R.style.DroidFsTheme_Oled
            MODE_SYSTEM -> if (isLightTheme(context)) R.style.DroidFsTheme_Light else R.style.DroidFsTheme_Dark
            else -> R.style.DroidFsTheme_Dark
        }
    }

    fun toResourceId(): Int {
        if (color == ACCENT_DYNAMIC) {
            return R.style.DynamicColor
        }
        return when (mode) {
            MODE_LIGHT -> R.style.DroidFsTheme_Light
            MODE_OLED -> R.style.DroidFsTheme_Oled
            else -> R.style.DroidFsTheme_Dark
        }
    }

    fun toAccentOverlayResourceId(): Int? {
        if (color == ACCENT_DYNAMIC) return null
        return when (color) {
            ACCENT_SKY, "blue" -> R.style.AccentOverlay_Sky
            ACCENT_INDIGO -> R.style.AccentOverlay_Indigo
            ACCENT_EMERALD, "green" -> R.style.AccentOverlay_Emerald
            ACCENT_PHOSPHOR -> R.style.AccentOverlay_Phosphor
            ACCENT_AMBER, "yellow", "orange" -> R.style.AccentOverlay_Amber
            ACCENT_ROSE, "red", "pink" -> R.style.AccentOverlay_Rose
            ACCENT_VIOLET, "purple" -> R.style.AccentOverlay_Violet
            ACCENT_CUSTOM -> R.style.AccentOverlay_Sky
            else -> R.style.AccentOverlay_Sky
        }
    }

    override fun equals(other: Any?): Boolean {
        if (other !is Theme) return false
        return other.color == color && other.mode == mode && other.customHex == customHex
    }

    override fun hashCode(): Int {
        var result = color.hashCode()
        result = 31 * result + mode.hashCode()
        result = 31 * result + customHex.hashCode()
        return result
    }

    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeString(color)
        dest.writeString(mode)
        dest.writeString(customHex)
    }

    companion object {
        const val MODE_DARK = "dark"
        const val MODE_LIGHT = "light"
        const val MODE_OLED = "oled"
        const val MODE_SYSTEM = "system"

        const val ACCENT_DYNAMIC = "dynamic"
        const val ACCENT_SKY = "sky"
        const val ACCENT_INDIGO = "indigo"
        const val ACCENT_EMERALD = "emerald"
        const val ACCENT_PHOSPHOR = "phosphor"
        const val ACCENT_AMBER = "amber"
        const val ACCENT_ROSE = "rose"
        const val ACCENT_VIOLET = "violet"
        const val ACCENT_CUSTOM = "custom"

        const val DEFAULT_CUSTOM_HEX = "#38BDF8"

        @JvmField
        val CREATOR = object : Parcelable.Creator<Theme> {
            override fun createFromParcel(parcel: Parcel) = Theme(parcel)
            override fun newArray(size: Int) = arrayOfNulls<Theme>(size)
        }

        fun fromSharedPrefs(sharedPrefs: SharedPreferences): Theme {
            val color = sharedPrefs.getString(Constants.PREF_ACCENT_COLOR, ACCENT_SKY) ?: ACCENT_SKY
            val legacyBlack = sharedPrefs.getBoolean("black_theme", false)
            val defaultMode = if (legacyBlack) MODE_OLED else MODE_DARK
            val mode = sharedPrefs.getString(Constants.PREF_THEME_MODE, defaultMode) ?: defaultMode
            val customHex = sharedPrefs.getString(Constants.PREF_CUSTOM_ACCENT_HEX, DEFAULT_CUSTOM_HEX)
                ?: DEFAULT_CUSTOM_HEX
            return Theme(color, mode, customHex)
        }
    }
}