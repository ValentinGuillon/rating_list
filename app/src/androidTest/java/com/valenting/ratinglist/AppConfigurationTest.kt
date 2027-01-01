package com.valenting.ratinglist

import android.content.ComponentName
import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
class AppConfigurationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun debugAppHasDistinctPackageAndLabel() {
        val packageManager = context.packageManager
        val launcher = packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        assertEquals("com.valenting.ratinglist.debug", context.packageName)
        assertEquals("Rating List (debug)", context.applicationInfo.loadLabel(packageManager).toString())
        assertEquals("Rating List (debug)", launcher.loadLabel(packageManager).toString())
    }

    @Test
    @Suppress("DEPRECATION")
    fun initialPublicVersionMatchesReleaseName() {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        assertEquals("1.0.0", info.versionName)
        assertEquals(1, info.versionCode)
    }

    @Test
    fun androidBackupCannotRestoreOnlyPartOfAnEnrolledProfile() {
        assertFalse(context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP != 0)
        val domains = setOf("root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref")
        fun readRules(resource: Int): Map<String, Set<String>> {
            val exclusions = mutableMapOf<String, MutableSet<String>>()
            val parser = context.resources.getXml(resource)
            try {
                var section = ""
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType != XmlPullParser.START_TAG) continue
                    when (parser.name) {
                        "full-backup-content", "cloud-backup", "device-transfer" -> {
                            section = parser.name
                            assertTrue(exclusions.put(section, mutableSetOf()) == null)
                        }
                        "include" -> throw AssertionError("Unexpected Android backup inclusion")
                        "exclude" -> {
                            assertEquals(".", parser.getAttributeValue(null, "path"))
                            assertTrue(exclusions.getValue(section).add(parser.getAttributeValue(null, "domain")))
                        }
                    }
                }
            } finally { parser.close() }
            return exclusions
        }
        assertEquals(mapOf("full-backup-content" to domains), readRules(R.xml.backup_rules))
        assertEquals(mapOf("cloud-backup" to domains, "device-transfer" to domains),
            readRules(R.xml.data_extraction_rules))
    }
}
