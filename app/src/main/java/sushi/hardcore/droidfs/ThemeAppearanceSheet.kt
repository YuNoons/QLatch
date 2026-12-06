package sushi.hardcore.droidfs

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textfield.TextInputEditText

/**
 * Modern Material 3 BottomSheet for switching between Light / Dark / OLED / System themes
 * and picking preset or custom HEX accent colors (inspired by the HTML design prototypes).
 */
object ThemeAppearanceSheet {

    fun show(
        activity: BaseActivity,
        prefs: SharedPreferences,
        onApplied: () -> Unit,
    ) {
        val dialog = BottomSheetDialog(activity)
        val root = LayoutInflater.from(activity).inflate(R.layout.sheet_appearance, null, false)
        dialog.setContentView(root)

        val currentTheme = Theme.fromSharedPrefs(prefs)
        var selectedMode = currentTheme.mode
        var selectedAccent = currentTheme.color
        var selectedCustomHex = currentTheme.customHex

        val modeToggleGroup = root.findViewById<MaterialButtonToggleGroup>(R.id.toggle_theme_mode)
        val swatchesRow = root.findViewById<LinearLayout>(R.id.container_accent_swatches)
        val btnDynamic = root.findViewById<MaterialButton>(R.id.btn_accent_dynamic)
        val customHexInput = root.findViewById<TextInputEditText>(R.id.input_custom_hex)
        val customPreview = root.findViewById<View>(R.id.view_custom_hex_preview)
        val btnApplyCustom = root.findViewById<MaterialButton>(R.id.btn_apply_custom_hex)
        val btnDone = root.findViewById<MaterialButton>(R.id.btn_appearance_done)

        // Preselect current theme mode
        val modeBtnId = when (selectedMode) {
            Theme.MODE_LIGHT -> R.id.btn_mode_light
            Theme.MODE_OLED -> R.id.btn_mode_oled
            Theme.MODE_SYSTEM -> R.id.btn_mode_system
            else -> R.id.btn_mode_dark
        }
        modeToggleGroup.check(modeBtnId)
        modeToggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedMode = when (checkedId) {
                R.id.btn_mode_light -> Theme.MODE_LIGHT
                R.id.btn_mode_oled -> Theme.MODE_OLED
                R.id.btn_mode_system -> Theme.MODE_SYSTEM
                else -> Theme.MODE_DARK
            }
            if (selectedAccent == Theme.ACCENT_DYNAMIC) {
                selectedAccent = Theme.ACCENT_SKY
            }
        }

        // Dynamic color button (Android 12+)
        btnDynamic.visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) View.VISIBLE else View.GONE
        fun updateDynamicButtonStyle() {
            val isSelected = selectedAccent == Theme.ACCENT_DYNAMIC
            btnDynamic.strokeWidth = if (isSelected) (2 * activity.resources.displayMetrics.density).toInt() else 0
        }
        updateDynamicButtonStyle()

        fun renderSwatches() {
            swatchesRow.removeAllViews()
            val density = activity.resources.displayMetrics.density
            val sizePx = (40 * density).toInt()
            val marginPx = (8 * density).toInt()

            ThemeAccentHelper.PRESETS.forEach { preset ->
                val isSelected = selectedAccent == preset.key
                val swatch = View(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                        marginEnd = marginPx
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(preset.hexColor)
                        if (isSelected) {
                            setStroke((3 * density).toInt(), Color.WHITE)
                        }
                    }
                    contentDescription = activity.getString(preset.nameResId)
                    scaleX = if (isSelected) 1.12f else 1.0f
                    scaleY = if (isSelected) 1.12f else 1.0f
                    setOnClickListener {
                        selectedAccent = preset.key
                        customHexInput.setText(preset.hexString)
                        renderSwatches()
                        updateDynamicButtonStyle()
                    }
                }
                swatchesRow.addView(swatch)
            }
        }

        btnDynamic.setOnClickListener {
            selectedAccent = Theme.ACCENT_DYNAMIC
            renderSwatches()
            updateDynamicButtonStyle()
        }

        fun updateCustomPreview(hex: String) {
            val parsed = ThemeAccentHelper.parseHexOrDefault(hex)
            customPreview.backgroundTintList = ColorStateList.valueOf(parsed)
        }

        customHexInput.setText(selectedCustomHex)
        updateCustomPreview(selectedCustomHex)
        customHexInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val value = s?.toString().orEmpty()
                if (ThemeAccentHelper.isValidHex(value)) {
                    updateCustomPreview(value)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnApplyCustom.setOnClickListener {
            val raw = customHexInput.text?.toString().orEmpty().trim()
            if (!ThemeAccentHelper.isValidHex(raw)) {
                Toast.makeText(activity, R.string.invalid_hex_color, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            selectedCustomHex = if (raw.startsWith("#")) raw.uppercase() else "#${raw.uppercase()}"
            selectedAccent = Theme.ACCENT_CUSTOM
            updateCustomPreview(selectedCustomHex)
            renderSwatches()
            updateDynamicButtonStyle()
            Toast.makeText(activity, R.string.custom_accent_selected, Toast.LENGTH_SHORT).show()
        }

        btnDone.setOnClickListener {
            prefs.edit()
                .putString(Constants.PREF_THEME_MODE, selectedMode)
                .putBoolean("black_theme", selectedMode == Theme.MODE_OLED)
                .putString(Constants.PREF_ACCENT_COLOR, selectedAccent)
                .putString(Constants.PREF_CUSTOM_ACCENT_HEX, selectedCustomHex)
                .apply()
            dialog.dismiss()
            onApplied()
        }

        renderSwatches()
        dialog.show()
    }
}
