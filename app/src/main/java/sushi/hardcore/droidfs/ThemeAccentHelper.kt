package sushi.hardcore.droidfs

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.TypedValue
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils

/**
 * Resolves active accent colors (preset, Material You, or user-defined HEX) and derives
 * accessible soft containers and foreground colors.
 */
object ThemeAccentHelper {

    data class AccentPreset(
        val key: String,
        val nameResId: Int,
        @ColorInt val hexColor: Int,
        val hexString: String,
    )

    val PRESETS: List<AccentPreset> = listOf(
        AccentPreset(Theme.ACCENT_SKY, R.string.accent_sky, Color.parseColor("#38BDF8"), "#38BDF8"),
        AccentPreset(Theme.ACCENT_INDIGO, R.string.accent_indigo, Color.parseColor("#4F46E5"), "#4F46E5"),
        AccentPreset(Theme.ACCENT_EMERALD, R.string.accent_emerald, Color.parseColor("#10B981"), "#10B981"),
        AccentPreset(Theme.ACCENT_PHOSPHOR, R.string.accent_phosphor, Color.parseColor("#00FF66"), "#00FF66"),
        AccentPreset(Theme.ACCENT_AMBER, R.string.accent_amber, Color.parseColor("#F59E0B"), "#F59E0B"),
        AccentPreset(Theme.ACCENT_ROSE, R.string.accent_rose, Color.parseColor("#F43F5E"), "#F43F5E"),
        AccentPreset(Theme.ACCENT_VIOLET, R.string.accent_violet, Color.parseColor("#8B5CF6"), "#8B5CF6"),
    )

    @ColorInt
    fun parseHexOrDefault(hex: String?, @ColorInt fallback: Int = Color.parseColor("#38BDF8")): Int {
        if (hex.isNullOrBlank()) return fallback
        val normalized = if (hex.startsWith("#")) hex.trim() else "#${hex.trim()}"
        return try {
            Color.parseColor(normalized)
        } catch (_: IllegalArgumentException) {
            fallback
        }
    }

    fun isValidHex(hex: String): Boolean {
        val cleaned = hex.trim().removePrefix("#")
        return cleaned.length == 6 && cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    @ColorInt
    fun getAccentColor(context: Context, theme: Theme): Int {
        if (theme.color == Theme.ACCENT_CUSTOM) {
            return parseHexOrDefault(theme.customHex)
        }
        val typedValue = TypedValue()
        return if (context.theme.resolveAttribute(android.R.attr.colorPrimary, typedValue, true)) {
            typedValue.data
        } else {
            Color.parseColor("#38BDF8")
        }
    }

    @ColorInt
    fun getAccentSoftColor(context: Context, theme: Theme): Int {
        val accent = getAccentColor(context, theme)
        val alpha = if (theme.isLightTheme(context)) 34 else 42
        return ColorUtils.setAlphaComponent(accent, alpha)
    }

    @ColorInt
    fun getOnAccentColor(@ColorInt accentColor: Int): Int {
        return if (ColorUtils.calculateLuminance(accentColor) > 0.45) {
            Color.parseColor("#090D16")
        } else {
            Color.WHITE
        }
    }

    fun accentStateList(context: Context, theme: Theme): ColorStateList {
        return ColorStateList.valueOf(getAccentColor(context, theme))
    }

    fun onAccentStateList(context: Context, theme: Theme): ColorStateList {
        return ColorStateList.valueOf(getOnAccentColor(getAccentColor(context, theme)))
    }
}
