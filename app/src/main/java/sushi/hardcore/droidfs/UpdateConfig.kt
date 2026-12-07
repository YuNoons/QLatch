package sushi.hardcore.droidfs

/**
 * GitHub repository used for self-updates.
 *
 * Change these two values to your own repository (for example "my-name" and
 * "QLatch"). The repository must publish releases with an attached .apk asset.
 */
object UpdateConfig {
    const val GITHUB_OWNER = "CHANGE_ME_GITHUB_OWNER"
    const val GITHUB_REPO = "QLatch"

    const val LATEST_RELEASE_API =
        "https://api.github.com/repos/" + GITHUB_OWNER + "/" + GITHUB_REPO + "/releases/latest"

    const val USER_AGENT = "QLatch-Updater"
    const val REQUEST_TIMEOUT_MS = 20_000

    const val PREF_AUTO_CHECK = "auto_check_updates"
    const val PREF_LAST_CHECK = "last_update_check"
    const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

    fun isConfigured(): Boolean {
        return GITHUB_OWNER.isNotBlank() &&
            !GITHUB_OWNER.startsWith("CHANGE_ME", ignoreCase = true) &&
            GITHUB_REPO.isNotBlank()
    }
}
