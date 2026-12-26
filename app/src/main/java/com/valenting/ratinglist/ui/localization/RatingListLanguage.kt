package com.valenting.ratinglist.ui.localization

import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.valenting.ratinglist.data.preferences.AppLanguage
import java.util.Locale

val LocalUse24HourClock = staticCompositionLocalOf { true }

/** Change Compose string/plural resources without recreating the Activity or mutating user data. */
@Composable
fun RatingListLanguage(language: AppLanguage, use24HourClock: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val resources = remember(context, configuration, language) {
        val localized = Configuration(configuration).apply {
            setLocales(LocaleList(Locale.forLanguageTag(language.tag)))
        }
        context.createConfigurationContext(localized).resources
    }
    CompositionLocalProvider(LocalResources provides resources, LocalUse24HourClock provides use24HourClock, content = content)
}
