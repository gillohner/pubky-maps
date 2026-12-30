package to.pubky.maps.ui

import java.io.DataInputStream
import java.io.File
import java.net.JarURLConnection
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PhoneContrastTest {
    @Test
    fun mediumAndHighContrastAndHighContrastTextAskForMoreContrast() {
        assertFalse(asksForHighContrast(contrast = 0f, highContrastText = false))
        assertFalse(asksForHighContrast(contrast = -0.5f, highContrastText = false))
        assertTrue(asksForHighContrast(contrast = 0.5f, highContrastText = false))
        assertTrue(asksForHighContrast(contrast = 1f, highContrastText = false))
        assertTrue(asksForHighContrast(contrast = 0f, highContrastText = true))
    }

    @Test
    fun apiGatedAccessibilityAndContrastListenersStayOutOfBaseClassesAndLambdas() {
        val loader = checkNotNull(PhoneContrastTest::class.java.classLoader)
        val markerUrl = assertNotNull(loader.getResource("to/pubky/maps/ui/PhoneContrast_androidKt.class"))
        val allClasses: List<Pair<String, ByteArray>> =
            when (markerUrl.protocol) {
                "file" -> {
                    val uiDir = checkNotNull(File(markerUrl.toURI()).parentFile)
                    uiDir
                        .listFiles { file -> file.isFile && file.name.endsWith(".class") }
                        .orEmpty()
                        .map { it.name to it.readBytes() }
                }

                "jar" -> {
                    val conn = markerUrl.openConnection() as JarURLConnection
                    JarFile(File(conn.jarFileURL.toURI())).use { jar ->
                        jar
                            .entries()
                            .asSequence()
                            .filter { !it.isDirectory && it.name.startsWith("to/pubky/maps/ui/") && it.name.endsWith(".class") }
                            .map { entry -> entry.name.substringAfterLast('/') to jar.getInputStream(entry).readBytes() }
                            .toList()
                    }
                }

                else -> {
                    error("Unsupported class resource protocol: ${markerUrl.protocol}")
                }
            }
        val baseClasses =
            allClasses
                .filter { (name, _) ->
                    name == "PhoneContrast_androidKt.class" ||
                        name.startsWith("PhoneContrast_androidKt$") ||
                        name == "AssistiveService_androidKt.class" ||
                        name.startsWith("AssistiveService_androidKt$")
                }.sortedBy { it.first }
        assertTrue(baseClasses.any { it.first == "PhoneContrast_androidKt.class" })
        assertTrue(baseClasses.any { it.first == "AssistiveService_androidKt.class" })
        val forbidden =
            listOf(
                "ContrastChangeListener",
                "HighContrastTextStateChangeListener",
                "AccessibilityServicesStateChangeListener",
            )
        val leaks = mutableListOf<String>()
        for ((name, bytes) in baseClasses) {
            val utf8s = readConstantPoolUtf8s(bytes)
            for (symbol in forbidden) {
                if (utf8s.any { symbol in it }) {
                    leaks += "$name references $symbol"
                }
            }
        }
        assertEquals(emptyList(), leaks, "Checked ${baseClasses.joinToString { it.first }}: $leaks")
        val requiredHelpers =
            listOf(
                "Api34Contrast.class" to "ContrastChangeListener",
                "Api36HighContrastText.class" to "HighContrastTextStateChangeListener",
                "Api33AccessibilityServices.class" to "AccessibilityServicesStateChangeListener",
            )
        for ((helperName, listenerSymbol) in requiredHelpers) {
            val helperBytes =
                allClasses.firstOrNull { it.first == helperName }?.second
                    ?: error("Missing @RequiresApi helper $helperName")
            val utf8s = readConstantPoolUtf8s(helperBytes)
            assertTrue(
                utf8s.any { "Landroidx/annotation/RequiresApi;" in it },
                "$helperName must carry @RequiresApi",
            )
            assertTrue(
                utf8s.any { listenerSymbol in it },
                "$helperName should encapsulate $listenerSymbol",
            )
        }
    }

    private fun readConstantPoolUtf8s(bytes: ByteArray): List<String> {
        val out = mutableListOf<String>()
        DataInputStream(bytes.inputStream()).use { data ->
            check(data.readInt() == 0xCAFEBABE.toInt())
            data.readUnsignedShort()
            data.readUnsignedShort()
            val count = data.readUnsignedShort()
            var index = 1
            while (index < count) {
                when (val tag = data.readUnsignedByte()) {
                    1 -> {
                        out += data.readUTF()
                    }

                    3, 4, 9, 10, 11, 12, 17, 18 -> {
                        data.skipBytes(4)
                    }

                    5, 6 -> {
                        data.skipBytes(8)
                        index++
                    }

                    7, 8, 16, 19, 20 -> {
                        data.skipBytes(2)
                    }

                    15 -> {
                        data.skipBytes(3)
                    }

                    else -> {
                        error("Unknown constant pool tag $tag at index $index")
                    }
                }
                index++
            }
        }
        return out
    }
}
