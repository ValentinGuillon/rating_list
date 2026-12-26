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
