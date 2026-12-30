package com.valenting.ratinglist.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLanguageTest {
    @Test fun persistedTagsAreStable() {
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("en"))
        assertEquals(AppLanguage.FRENCH, AppLanguage.fromTag("fr"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag(null))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("unknown"))
    }

    @Test fun languageToggleIsReversible() {
        assertEquals(AppLanguage.FRENCH, AppLanguage.ENGLISH.other())
        assertEquals(AppLanguage.ENGLISH, AppLanguage.FRENCH.other())
    }

    @Test fun defaultThemeFollowsSystemUntilExplicitSelection() {
        assertNull(AppPreferences().darkTheme)
    }

    @Test fun defaultEnglishIsNotEvidenceOfAnExplicitSelection() {
        val fresh = LocalAppSettings.fromStored(null, null, null)
        assertEquals(AppPreferences(), fresh.preferences)
        assertEquals(false, fresh.languageSelected)
        val invalid = LocalAppSettings.fromStored("unknown", true, false)
        assertEquals(AppLanguage.ENGLISH, invalid.preferences.language)
        assertEquals(false, invalid.languageSelected)
        assertEquals(true, invalid.preferences.darkTheme)
        assertFalse(invalid.preferences.use24HourClock)
    }

    @Test fun bothExistingLanguageTagsCountAsExplicitSelections() {
        for (language in AppLanguage.entries) {
            val stored = LocalAppSettings.fromStored(language.tag, false, false)
            assertEquals(true, stored.languageSelected)
            assertEquals(AppPreferences(language, false, use24HourClock = false), stored.preferences)
        }
    }

    @Test fun readFailureIsUnknownRatherThanAnUnselectedLanguage() {
        val failed = LocalAppSettings.readFailure()
        assertNull(failed.languageSelected)
        assertNull(failed.themeSelected)
        assertTrue(failed.preferences.readFailed)
    }

    @Test fun explicitThemeChoiceIsSeparateFromLanguageAndSystemFallback() {
        val fresh = LocalAppSettings.fromStored(null, null, null)
        assertEquals(false, fresh.themeSelected)
        assertEquals(false, LocalAppSettings.fromStored("en", null, null).themeSelected)
        assertEquals(true, LocalAppSettings.fromStored("en", false, null).themeSelected)
        assertEquals(true, LocalAppSettings.fromStored("fr", true, null).themeSelected)
        val restored = LocalAppSettings.fromStored("fr", null, null, themeChosen = true)
        assertEquals(true, restored.themeSelected)
        assertNull(restored.preferences.darkTheme)
    }
    @Test fun homeMenuAcknowledgmentIsIndependentOfIntroductionAndPortableSettings() {
        val fresh = LocalAppSettings.fromStored(null, null, null)
        assertEquals(false, fresh.homeMenuAcknowledged)
        val introduced = LocalAppSettings.fromStored("en", false, null, welcomeAcknowledged = true)
        assertEquals(false, introduced.homeMenuAcknowledged)
        val opened = LocalAppSettings.fromStored("en", false, null, welcomeAcknowledged = true, homeMenuAcknowledged = true)
        assertEquals(true, opened.homeMenuAcknowledged)
        assertEquals(introduced.copy(homeMenuAcknowledged = true), opened)
        assertEquals(introduced.preferences, opened.preferences)
        assertNull(LocalAppSettings.readFailure().homeMenuAcknowledged)
    }
    @Test fun welcomeAcknowledgmentIsLocalAndIndependentOfStartupChoices() {
        val fresh = LocalAppSettings.fromStored(null, null, null)
        assertEquals(false, fresh.welcomeAcknowledged)
        val chosen = LocalAppSettings.fromStored("en", false, null)
        assertEquals(false, chosen.welcomeAcknowledged)
        val acknowledged = LocalAppSettings.fromStored("en", false, null, welcomeAcknowledged = true)
        assertEquals(true, acknowledged.welcomeAcknowledged)
        assertEquals(chosen.preferences, acknowledged.preferences)
        assertEquals(chosen.copy(welcomeAcknowledged = true), acknowledged)
        assertEquals(false, LocalAppSettings.fromStored("fr", true, false, welcomeAcknowledged = false).welcomeAcknowledged)
        assertNull(LocalAppSettings.readFailure().welcomeAcknowledged)
    }

}
