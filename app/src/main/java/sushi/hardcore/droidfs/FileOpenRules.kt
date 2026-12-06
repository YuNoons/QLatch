package sushi.hardcore.droidfs

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.util.Locale

/**
 * Manages per-extension file opening rules stored in SharedPreferences.
 *
 * Format in SharedPreferences: "pdf=EXTERNAL;png=INTERNAL;jpg=INTERNAL"
 */
object FileOpenRules {

    enum class OpenAction(val code: String) {
        ASK("ASK"),
        INTERNAL("INTERNAL"),
        EXTERNAL("EXTERNAL");

        companion object {
            fun fromCode(code: String?): OpenAction {
                return entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: ASK
            }
        }
    }

    /**
     * Normalizes user-entered extension string (strips leading dots and whitespace, lowercases).
     */
    fun normalizeExtension(raw: String): String {
        return raw.trim().trimStart('.').lowercase(Locale.ROOT)
            .replace("=", "")
            .replace(";", "")
    }

    /**
     * Parses multiple extensions separated by comma, space, or semicolon.
     */
    fun parseExtensions(input: String): List<String> {
        return input.split(',', ';', ' ')
            .map { normalizeExtension(it) }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun getAllRules(prefs: SharedPreferences): LinkedHashMap<String, OpenAction> {
        val raw = prefs.getString(Constants.PREF_FILE_OPEN_RULES, "") ?: ""
        val result = LinkedHashMap<String, OpenAction>()
        if (raw.isBlank()) return result
        raw.split(';').forEach { entry ->
            val parts = entry.split('=', limit = 2)
            if (parts.size == 2) {
                val ext = normalizeExtension(parts[0])
                val action = OpenAction.fromCode(parts[1])
                if (ext.isNotEmpty() && action != OpenAction.ASK) {
                    result[ext] = action
                }
            }
        }
        return result
    }

    fun saveAllRules(prefs: SharedPreferences, rules: Map<String, OpenAction>) {
        val encoded = rules.entries
            .filter { it.key.isNotBlank() && it.value != OpenAction.ASK }
            .joinToString(";") { "${normalizeExtension(it.key)}=${it.value.code}" }
        prefs.edit().putString(Constants.PREF_FILE_OPEN_RULES, encoded).apply()
    }

    fun setRule(prefs: SharedPreferences, extension: String, action: OpenAction) {
        val ext = normalizeExtension(extension)
        if (ext.isEmpty()) return
        val rules = getAllRules(prefs)
        if (action == OpenAction.ASK) {
            rules.remove(ext)
        } else {
            rules[ext] = action
        }
        saveAllRules(prefs, rules)
    }

    fun removeRule(prefs: SharedPreferences, extension: String) {
        val ext = normalizeExtension(extension)
        val rules = getAllRules(prefs)
        if (rules.remove(ext) != null) {
            saveAllRules(prefs, rules)
        }
    }

    /**
     * Resolves the configured opening action for a file path based on its extension.
     */
    fun resolveAction(prefs: SharedPreferences, filePath: String): OpenAction {
        val ext = File(filePath).extension.lowercase(Locale.ROOT)
        if (ext.isEmpty()) return OpenAction.ASK
        return getAllRules(prefs)[ext] ?: OpenAction.ASK
    }

    fun actionLabel(context: Context, action: OpenAction): String {
        return when (action) {
            OpenAction.EXTERNAL -> context.getString(R.string.file_rule_action_external)
            OpenAction.INTERNAL -> context.getString(R.string.file_rule_action_internal)
            OpenAction.ASK -> context.getString(R.string.file_rule_action_default)
        }
    }

    fun buildSummary(context: Context, prefs: SharedPreferences): String {
        val rules = getAllRules(prefs)
        if (rules.isEmpty()) {
            return context.getString(R.string.file_open_rules_summary_empty)
        }
        val preview = rules.entries.take(3).joinToString(", ") { (ext, action) ->
            val shortTag = when (action) {
                OpenAction.EXTERNAL -> context.getString(R.string.file_rule_short_external)
                OpenAction.INTERNAL -> context.getString(R.string.file_rule_short_internal)
                OpenAction.ASK -> context.getString(R.string.file_rule_short_default)
            }
            ".$ext → $shortTag"
        }
        val suffix = if (rules.size > 3) " (+${rules.size - 3})" else ""
        return context.getString(R.string.file_open_rules_summary_count, rules.size, "$preview$suffix")
    }
}
