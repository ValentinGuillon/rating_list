package com.valenting.ratinglist.data.preferences

enum class AppLanguage(val tag: String) {
    ENGLISH("en"),
    FRENCH("fr");

    fun other(): AppLanguage = if (this == ENGLISH) FRENCH else ENGLISH

    companion object {
        fun fromTag(tag: String?): AppLanguage = entries.firstOrNull { it.tag == tag } ?: ENGLISH
    }
}

data class AppPreferences(
    val language: AppLanguage = AppLanguage.ENGLISH,
    // null follows the device theme until the first explicit user selection.
    val darkTheme: Boolean? = null,
    val readFailed: Boolean = false,
    val use24HourClock: Boolean = true,
)

/** Local startup state is not part of the portable profile preferences. */
data class LocalAppSettings(
    val preferences: AppPreferences,
    // null means the store could not be read, not that no language was chosen.
    val languageSelected: Boolean?,
    val themeSelected: Boolean? = languageSelected?.let { preferences.darkTheme != null },
    // Device-local acknowledgment. Null means settings could not be read.
    val welcomeAcknowledged: Boolean? = languageSelected?.let { false },
    // Opening the highlighted Home menu is a separate, device-local choice.
    val homeMenuAcknowledged: Boolean? = languageSelected?.let { false },
) {
    companion object {
        fun fromStored(languageTag: String?, darkTheme: Boolean?, use24HourClock: Boolean?,
            themeChosen: Boolean? = null, welcomeAcknowledged: Boolean? = null,
            homeMenuAcknowledged: Boolean? = null): LocalAppSettings =
            LocalAppSettings(
                preferences = AppPreferences(
                    language = AppLanguage.fromTag(languageTag),
                    darkTheme = darkTheme,
                    use24HourClock = use24HourClock ?: true,
                ),
                languageSelected = AppLanguage.entries.any { it.tag == languageTag },
                themeSelected = darkTheme != null || themeChosen == true,
                welcomeAcknowledged = welcomeAcknowledged == true,
                homeMenuAcknowledged = homeMenuAcknowledged == true,
            )

        fun readFailure(): LocalAppSettings = LocalAppSettings(AppPreferences(readFailed = true), null)
    }
}
