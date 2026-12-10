package sushi.hardcore.droidfs

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import java.io.File
import java.util.Locale

/**
 * File opening rules with two levels:
 * 1. an optional per-extension override;
 * 2. a per-category default.
 *
 * Resolution order for a tapped file:
 * extension override -> category rule -> built-in QLatch viewer.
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

    enum class Category(
        val key: String,
        @StringRes val labelRes: Int,
        val extensions: List<String>,
    ) {
        IMAGE(
            "image",
            R.string.open_with_images,
            listOf("jpg", "jpeg", "jfif", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "dng", "tif", "tiff", "jxl"),
        ),
        VIDEO(
            "video",
            R.string.open_with_videos,
            listOf("mp4", "mkv", "webm", "mov", "m4v", "3gp"),
        ),
        AUDIO(
            "audio",
            R.string.open_with_audio,
            listOf("mp3", "m4a", "ogg", "opus", "wav", "flac", "aac"),
        ),
        DOCUMENT(
            "document",
            R.string.open_with_documents,
            listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp"),
        ),
        TEXT(
            "text",
            R.string.open_with_text,
            listOf("txt", "md", "json", "log", "xml", "csv", "html", "htm"),
        ),
        OTHER(
            "other",
            R.string.open_with_other,
            emptyList(),
        );

        companion object {
            fun fromKey(key: String?): Category? {
                return entries.firstOrNull { it.key.equals(key, ignoreCase = true) }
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

    // ----- extension rules -----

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

    // ----- category rules -----

    fun getCategoryRules(prefs: SharedPreferences): LinkedHashMap<String, OpenAction> {
        val raw = prefs.getString(Constants.PREF_FILE_OPEN_CATEGORY_RULES, "") ?: ""
        val result = LinkedHashMap<String, OpenAction>()
        if (raw.isBlank()) return result
        raw.split(';').forEach { entry ->
            val parts = entry.split('=', limit = 2)
            if (parts.size == 2) {
                val category = Category.fromKey(parts[0]) ?: return@forEach
                val action = OpenAction.fromCode(parts[1])
                if (action != OpenAction.ASK) {
                    result[category.key] = action
                }
            }
        }
        return result
    }

    fun getCategoryPackages(prefs: SharedPreferences): LinkedHashMap<String, String> {
        val raw = prefs.getString(Constants.PREF_FILE_OPEN_CATEGORY_PACKAGES, "") ?: ""
        val result = LinkedHashMap<String, String>()
        if (raw.isBlank()) return result
        raw.split(';').forEach { entry ->
            val parts = entry.split('=', limit = 2)
            if (parts.size == 2) {
                val category = Category.fromKey(parts[0]) ?: return@forEach
                val packageName = parts[1].trim()
                if (packageName.isNotEmpty()) {
                    result[category.key] = packageName
                }
            }
        }
        return result
    }

    fun saveCategoryRules(prefs: SharedPreferences, rules: Map<String, OpenAction>) {
        val encoded = rules.entries
            .filter { it.value != OpenAction.ASK }
            .joinToString(";") { "${it.key}=${it.value.code}" }
        prefs.edit().putString(Constants.PREF_FILE_OPEN_CATEGORY_RULES, encoded).apply()
    }

    fun saveCategoryPackages(prefs: SharedPreferences, packages: Map<String, String>) {
        val encoded = packages.entries
            .filter { it.value.isNotBlank() }
            .joinToString(";") { "${it.key}=${it.value.trim()}" }
        prefs.edit().putString(Constants.PREF_FILE_OPEN_CATEGORY_PACKAGES, encoded).apply()
    }

    fun getCategoryRule(prefs: SharedPreferences, category: Category): Rule {
        val action = getCategoryRules(prefs)[category.key] ?: OpenAction.ASK
        val packageName = if (action == OpenAction.EXTERNAL) {
            getCategoryPackages(prefs)[category.key]
        } else {
            null
        }
        return Rule(action, packageName)
    }

    fun setCategoryRule(
        prefs: SharedPreferences,
        category: Category,
        action: OpenAction,
        packageName: String? = null,
    ) {
        val rules = getCategoryRules(prefs)
        val packages = getCategoryPackages(prefs)
        if (action == OpenAction.ASK) {
            rules.remove(category.key)
            packages.remove(category.key)
        } else {
            rules[category.key] = action
            if (action == OpenAction.EXTERNAL && !packageName.isNullOrBlank()) {
                packages[category.key] = packageName
            } else {
                packages.remove(category.key)
            }
        }
        saveCategoryRules(prefs, rules)
        saveCategoryPackages(prefs, packages)
    }

    fun resetCategoryRule(prefs: SharedPreferences, category: Category) {
        val rules = getCategoryRules(prefs)
        val packages = getCategoryPackages(prefs)
        rules.remove(category.key)
        packages.remove(category.key)
        saveCategoryRules(prefs, rules)
        saveCategoryPackages(prefs, packages)
    }

    // ----- custom extensions in a category -----

    fun getExtensionCategories(prefs: SharedPreferences): LinkedHashMap<String, Category> {
        val raw = prefs.getString(Constants.PREF_FILE_OPEN_EXTENSION_CATEGORIES, "") ?: ""
        val result = LinkedHashMap<String, Category>()
        if (raw.isBlank()) return result
        raw.split(';').forEach { entry ->
            val parts = entry.split('=', limit = 2)
            if (parts.size == 2) {
                val ext = normalizeExtension(parts[0])
                val category = Category.fromKey(parts[1]) ?: return@forEach
                if (ext.isNotEmpty()) result[ext] = category
            }
        }
        return result
    }

    fun saveExtensionCategories(prefs: SharedPreferences, map: Map<String, Category>) {
        val encoded = map.entries
            .joinToString(";") { "${normalizeExtension(it.key)}=${it.value.key}" }
        prefs.edit().putString(Constants.PREF_FILE_OPEN_EXTENSION_CATEGORIES, encoded).apply()
    }

    fun knownCategoryForExtension(prefs: SharedPreferences, extension: String): Category? {
        val ext = normalizeExtension(extension)
        if (ext.isEmpty()) return null
        getExtensionCategories(prefs)[ext]?.let { return it }
        return Category.entries.firstOrNull { it != Category.OTHER && ext in it.extensions }
    }

    fun categoryForExtension(prefs: SharedPreferences, extension: String): Category? {
        val ext = normalizeExtension(extension)
        if (ext.isEmpty()) return null
        return knownCategoryForExtension(prefs, ext) ?: Category.OTHER
    }

    fun categoryForPath(prefs: SharedPreferences, filePath: String): Category? {
        val ext = File(filePath).extension.lowercase(Locale.ROOT)
        return categoryForExtension(prefs, ext)
    }

    fun addExtensionToCategory(
        prefs: SharedPreferences,
        category: Category,
        extension: String,
    ) {
        val ext = normalizeExtension(extension)
        if (ext.isEmpty()) return
        val map = getExtensionCategories(prefs)
        map[ext] = category
        saveExtensionCategories(prefs, map)
    }

    fun countCategoryExtensionOverrides(
        prefs: SharedPreferences,
        category: Category,
    ): Int {
        return getExtensionsForCategory(prefs, category).count { extension ->
            getRule(prefs, extension).action != OpenAction.ASK
        }
    }

    fun clearCategoryExtensionOverrides(
        prefs: SharedPreferences,
        category: Category,
    ) {
        val categoryExtensions = getExtensionsForCategory(prefs, category).toSet()
        val rules = getAllRules(prefs)
        val packages = getAllPackages(prefs)
        var changed = false
        for (extension in categoryExtensions) {
            if (rules.remove(extension) != null) changed = true
            if (packages.remove(extension) != null) changed = true
        }
        if (changed) {
            saveAllRules(prefs, rules)
            saveAllPackages(prefs, packages)
        }
    }

    fun getExtensionsForCategory(
        prefs: SharedPreferences,
        category: Category,
    ): List<String> {
        val custom = getExtensionCategories(prefs)
        val result = category.extensions.toMutableList()
        custom.forEach { (ext, assigned) ->
            if (assigned == category && ext !in result) {
                result.add(ext)
            }
        }
        if (category == Category.OTHER) {
            val knownBaseExtensions = Category.entries
                .filter { it != Category.OTHER }
                .flatMap { it.extensions }
                .toSet()
            getAllRules(prefs).keys.forEach { ext ->
                if (ext !in custom && ext !in knownBaseExtensions && ext !in result) {
                    result.add(ext)
                }
            }
        }
        return result
    }

    // ----- resolution -----

    fun resolveRule(prefs: SharedPreferences, filePath: String): Rule {
        val ext = File(filePath).extension.lowercase(Locale.ROOT)
        if (ext.isEmpty()) return Rule()
        return getRule(prefs, ext)
    }

    fun resolveEffectiveRule(prefs: SharedPreferences, filePath: String): Rule {
        val ext = File(filePath).extension.lowercase(Locale.ROOT)
        if (ext.isEmpty()) return Rule()
        val extensionRule = getRule(prefs, ext)
        if (extensionRule.action != OpenAction.ASK) {
            return extensionRule
        }
        val category = categoryForExtension(prefs, ext) ?: return Rule()
        return getCategoryRule(prefs, category)
    }

    fun resolveAction(prefs: SharedPreferences, filePath: String): OpenAction {
        return resolveEffectiveRule(prefs, filePath).action
    }

    // ----- labels -----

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

    private fun shortActionLabel(
        context: Context,
        action: OpenAction,
        packageName: String?,
    ): String {
        if (action == OpenAction.EXTERNAL && !packageName.isNullOrBlank()) {
            return ExternalAppCatalog.appLabel(context, packageName)
                ?: context.getString(R.string.file_rule_short_external)
        }
        return when (action) {
            OpenAction.EXTERNAL -> context.getString(R.string.file_rule_short_external)
            OpenAction.INTERNAL -> context.getString(R.string.file_rule_short_internal)
            OpenAction.ASK -> context.getString(R.string.file_rule_short_default)
        }
    }

    fun buildSummary(context: Context, prefs: SharedPreferences): String {
        val categoryRules = getCategoryRules(prefs)
        val extensionRules = getAllRules(prefs)
        if (categoryRules.isEmpty() && extensionRules.isEmpty()) {
            return context.getString(R.string.file_open_rules_summary_empty)
        }
        val parts = mutableListOf<String>()
        categoryRules.entries.take(3).forEach { (key, action) ->
            val category = Category.fromKey(key) ?: return@forEach
            val packageName = getCategoryPackages(prefs)[key]
            parts.add(
                "${context.getString(category.labelRes)} → " +
                    shortActionLabel(context, action, packageName)
            )
        }
        val remaining = 3 - parts.size
        if (remaining > 0) {
            val extensionPackages = getAllPackages(prefs)
            extensionRules.entries.take(remaining).forEach { (ext, action) ->
                parts.add(".$ext → " + shortActionLabel(context, action, extensionPackages[ext]))
            }
        }
        val total = categoryRules.size + extensionRules.size
        val suffix = if (total > 3) " (+${total - 3})" else ""
        return context.getString(
            R.string.file_open_rules_summary_count,
            total,
            parts.joinToString(", ") + suffix,
        )
    }
}
