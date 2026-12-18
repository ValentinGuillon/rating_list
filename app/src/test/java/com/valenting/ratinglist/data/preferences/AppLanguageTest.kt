package com.valenting.ratinglist.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
