package sushi.hardcore.droidfs.explorers

import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import sushi.hardcore.droidfs.BaseActivity
import sushi.hardcore.droidfs.R

/**
 * Renders and manages the floating modular bottom action dock in [ExplorerActivity],
 * plus its customization BottomSheet (enable/disable and reorder buttons).
 */
class ExplorerActionBarController(
    private val activity: BaseActivity,
    private val prefs: SharedPreferences,
    private val buttonsContainer: LinearLayout,
    private val configureButton: ImageButton,
    private val onActionClick: (String) -> Unit,
) {
    private var configuredActions = ExplorerActionRegistry.loadConfiguration(prefs)
    private var selectedCount: Int = 0
    private var hasSingleRegularFileSelected: Boolean = false
    private var usfExportEnabled: Boolean = false
    private var usfShareEnabled: Boolean = false

    init {
        configureButton.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            showConfigSheet()
        }
        render()
    }

    fun updateState(
        selectedCount: Int,
        hasSingleRegularFileSelected: Boolean,
        usfExportEnabled: Boolean,
        usfShareEnabled: Boolean,
    ) {
        this.selectedCount = selectedCount
        this.hasSingleRegularFileSelected = hasSingleRegularFileSelected
        this.usfExportEnabled = usfExportEnabled
        this.usfShareEnabled = usfShareEnabled
        render()
    }

    fun reloadAndRender() {
        configuredActions = ExplorerActionRegistry.loadConfiguration(prefs)
        render()
    }

    fun render() {
        buttonsContainer.removeAllViews()
        val inflater = LayoutInflater.from(activity)
        val accentColor = activity.currentAccentColor()
        val accentSoftColor = activity.currentAccentSoftColor()
        val destructiveColor = Color.parseColor("#F43F5E")
        val destructiveSoft = ColorUtils.setAlphaComponent(destructiveColor, 34)

        val enabledItems = configuredActions.filter { it.enabled }
        enabledItems.forEach { item ->
            val spec = item.spec
            val isActionEnabled = when {
                (spec.id == ExplorerActionRegistry.ACTION_EXPORT ||
                    spec.id == ExplorerActionRegistry.ACTION_EXPORT_VOLUME) && !usfExportEnabled -> false
                spec.id == ExplorerActionRegistry.ACTION_SHARE && !usfShareEnabled -> false
                spec.requiresSingleFile -> hasSingleRegularFileSelected
                spec.requiresSelection -> selectedCount > 0
                else -> true
            }

            val pillView = inflater.inflate(R.layout.item_explorer_action_pill, buttonsContainer, false)
            val card = pillView.findViewById<MaterialCardView>(R.id.card_action_pill)
            val icon = pillView.findViewById<ImageView>(R.id.icon_action_pill)
            val label = pillView.findViewById<TextView>(R.id.label_action_pill)

            icon.setImageResource(spec.iconRes)
            label.setText(spec.titleRes)

            val tintColor = if (spec.isDestructive) destructiveColor else accentColor
            val bgColor = if (spec.isDestructive) destructiveSoft else accentSoftColor

            icon.imageTintList = ColorStateList.valueOf(tintColor)
            if (isActionEnabled) {
                card.alpha = 1.0f
                if (spec.requiresSelection && selectedCount > 0) {
                    card.setCardBackgroundColor(bgColor)
                    card.strokeColor = ColorUtils.setAlphaComponent(tintColor, 110)
                } else if (spec.isDestructive) {
                    card.setCardBackgroundColor(destructiveSoft)
                    card.strokeColor = ColorUtils.setAlphaComponent(destructiveColor, 80)
                }
            } else {
                card.alpha = 0.42f
            }

            card.isEnabled = isActionEnabled
            card.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onActionClick(spec.id)
            }

            buttonsContainer.addView(pillView)
        }
    }

    fun showConfigSheet() {
        val dialog = BottomSheetDialog(activity)
        val root = LayoutInflater.from(activity).inflate(R.layout.sheet_action_bar_config, null, false)
        dialog.setContentView(root)

        val listContainer = root.findViewById<LinearLayout>(R.id.container_action_bar_items)
        val btnReset = root.findViewById<MaterialButton>(R.id.btn_reset_action_bar)
        val btnDone = root.findViewById<MaterialButton>(R.id.btn_action_bar_done)

        fun renderConfigList() {
            listContainer.removeAllViews()
            val inflater = LayoutInflater.from(activity)
            val accentColor = activity.currentAccentColor()

            configuredActions.forEachIndexed { index, item ->
                val row = inflater.inflate(R.layout.item_action_bar_config_row, listContainer, false)
                val icon = row.findViewById<ImageView>(R.id.icon_config_action)
                val title = row.findViewById<TextView>(R.id.text_config_action_title)
                val toggle = row.findViewById<MaterialSwitch>(R.id.switch_config_action)
                val btnUp = row.findViewById<ImageButton>(R.id.btn_move_up)
                val btnDown = row.findViewById<ImageButton>(R.id.btn_move_down)

                icon.setImageResource(item.spec.iconRes)
                icon.imageTintList = ColorStateList.valueOf(accentColor)
                title.setText(item.spec.titleRes)

                toggle.setOnCheckedChangeListener(null)
                toggle.isChecked = item.enabled
                toggle.setOnCheckedChangeListener { _, isChecked ->
                    item.enabled = isChecked
                    ExplorerActionRegistry.saveConfiguration(prefs, configuredActions)
                    render()
                }

                btnUp.isEnabled = index > 0
                btnUp.alpha = if (index > 0) 1.0f else 0.3f
                btnUp.setOnClickListener {
                    if (index > 0) {
                        val tmp = configuredActions[index - 1]
                        configuredActions[index - 1] = configuredActions[index]
                        configuredActions[index] = tmp
                        ExplorerActionRegistry.saveConfiguration(prefs, configuredActions)
                        renderConfigList()
                        render()
                    }
                }

                btnDown.isEnabled = index < configuredActions.lastIndex
                btnDown.alpha = if (index < configuredActions.lastIndex) 1.0f else 0.3f
                btnDown.setOnClickListener {
                    if (index < configuredActions.lastIndex) {
                        val tmp = configuredActions[index + 1]
                        configuredActions[index + 1] = configuredActions[index]
                        configuredActions[index] = tmp
                        ExplorerActionRegistry.saveConfiguration(prefs, configuredActions)
                        renderConfigList()
                        render()
                    }
                }

                listContainer.addView(row)
            }
        }

        btnReset.setOnClickListener {
            configuredActions = ExplorerActionRegistry.resetToDefault(prefs)
            renderConfigList()
            render()
        }

        btnDone.setOnClickListener { dialog.dismiss() }

        renderConfigList()
        dialog.show()
    }
}
