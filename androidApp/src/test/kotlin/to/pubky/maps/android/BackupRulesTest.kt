package to.pubky.maps.android

import android.app.Application
import android.content.res.XmlResourceParser
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.xmlpull.v1.XmlPullParser

/**
 * Settings (`filesDir/datastore/`) hold user vehicle and custom server settings and stay out of
 * Android Auto Backup and cloud/device transfers via explicit manifest rules.
 */
@RunWith(RobolectricTestRunner::class)
class BackupRulesTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun manifestExcludesDatastoreFromBackupsAndTransfers() {
        var fullBackupResId = 0
        var extractionRulesResId = 0
        app.assets.openXmlResourceParser("AndroidManifest.xml").use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.name == "application") {
                    for (i in 0 until parser.attributeCount) {
                        when (parser.getAttributeName(i)) {
                            "fullBackupContent" -> fullBackupResId = parser.getAttributeResourceValue(i, 0)
                            "dataExtractionRules" -> extractionRulesResId = parser.getAttributeResourceValue(i, 0)
                        }
                    }
                }
            }
        }
        assertTrue("android:fullBackupContent missing on <application>", fullBackupResId != 0)
        assertTrue("android:dataExtractionRules missing on <application>", extractionRulesResId != 0)

        assertTrue(
            "fullBackupContent must exclude datastore/",
            containsExclude(app.resources.getXml(fullBackupResId), tagName = null, domain = "file", path = "datastore/"),
        )
        assertTrue(
            "dataExtractionRules must exclude datastore/ in cloud-backup",
            containsExclude(
                app.resources.getXml(extractionRulesResId),
                tagName = "cloud-backup",
                domain = "file",
                path = "datastore/",
            ),
        )
        assertTrue(
            "dataExtractionRules must exclude datastore/ in device-transfer",
            containsExclude(
                app.resources.getXml(extractionRulesResId),
                tagName = "device-transfer",
                domain = "file",
                path = "datastore/",
            ),
        )
    }

    private fun containsExclude(
        parser: XmlResourceParser,
        tagName: String?,
        domain: String,
        path: String,
    ): Boolean {
        var inSection = tagName == null
        parser.use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                when (xml.eventType) {
                    XmlPullParser.START_TAG -> {
                        if (tagName != null && xml.name == tagName) {
                            inSection = true
                        } else if (inSection && xml.name == "exclude") {
                            val attrDomain = xml.getAttributeValue(null, "domain")
                            val attrPath = xml.getAttributeValue(null, "path")
                            if (attrDomain == domain && attrPath == path) return true
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        if (tagName != null && xml.name == tagName) inSection = false
                    }
                }
            }
        }
        return false
    }
}
