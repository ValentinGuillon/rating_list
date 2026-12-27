package com.valenting.ratinglist.ui.screens.template

import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.FieldType
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FieldLabelsTest {
    @Test fun revisedLabelsAreLocalizedWithoutChangingFieldTypes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun resources(language: String) = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply {
                setLocales(LocaleList(Locale.forLanguageTag(language)))
            }
        ).resources
        val en = resources("en")
        val fr = resources("fr")
        val expected = listOf(
            Triple(FieldType.LONG_TEXT, "Notepad", "Bloc-notes"),
            Triple(FieldType.NUMBER, "Number(s)", "Nombre(s)"),
            Triple(FieldType.DATE, "Date(s)", "Date(s)"),
            Triple(FieldType.PERIOD, "Period(s)", "Période(s)"),
            Triple(FieldType.DURATION, "Duration(s)", "Durée(s)"),
            Triple(FieldType.CHOICE, "Choice", "Choix"),
            Triple(FieldType.TAGS, "Tags", "Étiquettes"),
        )
        expected.forEach { (type, english, french) ->
            assertEquals(english, en.getString(type.labelResource()))
            assertEquals(french, fr.getString(type.labelResource()))
        }
        assertEquals("Secondary field", en.getString(R.string.preview_secondary_field))
        assertEquals("Champ secondaire", fr.getString(R.string.preview_secondary_field))
        assertEquals("-", en.getString(R.string.no_secondary_field))
        assertEquals("-", fr.getString(R.string.no_secondary_field))
    }
}
