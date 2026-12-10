package sushi.hardcore.droidfs

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.util.Locale

/**
 * Per-extension file opening rules.
 *
 * A rule can be:
 * - INTERNAL: always use the built-in QLatch viewer;
 * - EXTERNAL: open in an external app (chooser by default);
 * - EXTERNAL with a package: open in that specific installed app.
 *
 * Stored in SharedPreferences as "pdf=EXTERNAL;png=INTERNAL" and, separately,
 * "pdf=com.example.reader" for the selected app.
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

    data class Rule(
        val action: OpenAction = OpenAction.ASK,
        val packageName: String? = null,
    )

    fun normalizeExtension(raw: String): String {
        return raw.trim().trimStart('.').lowercase(Locale.ROOT)
            .replace("=", "")
            .replace(";", "")
    }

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

    fun getAllPackages(prefs: SharedPreferences): LinkedHashMap<String, String> {
        val raw = prefs.getString(Constants.PREF_FILE_OPEN_PACKAGES, "") ?: ""
        val result = LinkedHashMap<String, String>()
        if (raw.isBlank()) return result
        raw.split(';').forEach { entry ->
            val parts = entry.split('=', limit = 2)
            if (parts.size == 2) {
                val ext = normalizeExtension(parts[0])
                val packageName = parts[1].trim()
                if (ext.isNotEmpty() && packageName.isNotEmpty()) {
                    result[ext] = packageName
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

    fun saveAllPackages(prefs: SharedPreferences, packages: Map<String, String>) {
        val encoded = packages.entries
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
            .joinToString(";") { "${normalizeExtension(it.key)}=${it.value.trim()}" }
        prefs.edit().putString(Constants.PREF_FILE_OPEN_PACKAGES, encoded).apply()
    }

    fun getRule(prefs: SharedPreferences, extension: String): Rule {
        val ext = normalizeExtension(extension)
        if (ext.isEmpty()) return Rule()
        val action = getAllRules(prefs)[ext] ?: OpenAction.ASK
        val packageName = if (action == OpenAction.EXTERNAL) {
            getAllPackages(prefs)[ext]
        } else {
            null
        }
        return Rule(action, packageName)
    }

    fun setRule(
        prefs: SharedPreferences,
        extension: String,
        action: OpenAction,
        packageName: String? = null,
    ) {
        val ext = normalizeExtension(extension)
        if (ext.isEmpty()) return
        val rules = getAllRules(prefs)
        val packages = getAllPackages(prefs)
        if (action == OpenAction.ASK) {
            rules.remove(ext)
            packages.remove(ext)
        } else {
            rules[ext] = action
            if (action == OpenAction.EXTERNAL && !packageName.isNullOrBlank()) {
                packages[ext] = packageName
            } else {
                packages.remove(ext)
            }
        }
        saveAllRules(prefs, rules)
        saveAllPackages(prefs, packages)
    }

    fun removeRule(prefs: SharedPreferences, extension: String) {
        val ext = normalizeExtension(extension)
        val rules = getAllRules(prefs)
        val packages = getAllPackages(prefs)
        rules.remove(ext)
        packages.remove(ext)
        saveAllRules(prefs, rules)
        saveAllPackages(prefs, packages)
    }

    fun resolveRule(prefs: SharedPreferences, filePath: String): Rule {
        val ext = File(filePath).extension.lowercase(Locale.ROOT)
        if (ext.isEmpty()) return Rule()
        return getRule(prefs, ext)
    }

    fun resolveAction(prefs: SharedPreferences, filePath: String): OpenAction {
        return resolveRule(prefs, filePath).action
    }

    fun actionLabel(
        context: Context,
        action: OpenAction,
        packageName: String? = null,
    ): String {
        if (action == OpenAction.EXTERNAL && !packageName.isNullOrBlank()) {
            val appLabel = ExternalAppCatalog.appLabel(context, packageName)
            if (appLabel != null) {
                return context.getString(R.string.file_rule_action_app, appLabel)
            }
        }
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
        val packages = getAllPackages(prefs)
        val preview = rules.entries.take(3).joinToString(", ") { (ext, action) ->
            val shortTag = if (action == OpenAction.EXTERNAL && packages[ext] != null) {
                ExternalAppCatalog.appLabel(context, packages[ext]!!)
                    ?: context.getString(R.string.file_rule_short_external)
            } else {
                when (action) {
                    OpenAction.EXTERNAL -> context.getString(R.string.file_rule_short_external)
                    OpenAction.INTERNAL -> context.getString(R.string.file_rule_short_internal)
                    OpenAction.ASK -> context.getString(R.string.file_rule_short_default)
                }
            }
            ".$ext → $shortTag"
        }
        val suffix = if (rules.size > 3) " (+${rules.size - 3})" else ""
        return context.getString(R.string.file_open_rules_summary_count, rules.size, "$preview$suffix")
    }
}
