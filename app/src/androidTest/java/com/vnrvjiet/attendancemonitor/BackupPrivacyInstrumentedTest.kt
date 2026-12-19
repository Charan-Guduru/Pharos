package com.vnrvjiet.attendancemonitor

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
class BackupPrivacyInstrumentedTest {
    @Test
    fun platformBackupAndTransferExcludeCredentialPreferences() {
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val expected = mapOf(
            R.xml.backup_rules to setOf("full-backup-content"),
            R.xml.data_extraction_rules to setOf("cloud-backup", "device-transfer")
        )
        expected.forEach { (resource, scopes) ->
            val excludedIn = mutableSetOf<String>()
            var scope = ""
            resources.getXml(resource).use { parser ->
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType != XmlPullParser.START_TAG) continue
                    if (parser.name in scopes) scope = parser.name
                    if (parser.name == "exclude" &&
                        parser.getAttributeValue(null, "domain") == "sharedpref" &&
                        parser.getAttributeValue(null, "path") == "secure_attendance_prefs.xml"
                    ) {
                        excludedIn += scope
                    }
                }
            }
            assertEquals(scopes, excludedIn)
        }
    }
}
