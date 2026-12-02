package to.pubky.maps.write

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The spec's whitespace (`FROZEN_WHITESPACE`), as pubky-social-specs lists it; as code points, since
 * ktlint would turn `\u` escapes into characters no one can see.
 */
internal val SPEC_WHITESPACE =
    listOf(
        0x0009,
        0x000A,
        0x000B,
        0x000C,
        0x000D,
        0x0020,
        0x0085,
        0x00A0,
        0x1680,
        0x2000,
        0x2001,
        0x2002,
        0x2003,
        0x2004,
        0x2005,
        0x2006,
        0x2007,
        0x2008,
        0x2009,
        0x200A,
        0x2028,
        0x2029,
        0x202F,
        0x205F,
        0x3000,
    ).joinToString("") { Char(it).toString() }

class SpecTextTest {
    @Test
    fun postsAndPhotoDescriptionsAreTrimmedByTheSpecsWhitespace() {
        for (c in SPEC_WHITESPACE) {
            val code = "U+" + c.code.toString(16)
            assertEquals(4, postLength("${c}Nice$c"), code)
            assertFalse(canPost("$c$c"), "a post of only $code is nothing to say")
            assertEquals("The bar", photoAlt("${c}The bar$c"), code)
            assertNull(photoAlt("$c"), code)
            assertEquals(0, altLength("$c"), code)
        }
    }

    @Test
    fun controlCharactersTheSpecDoesNotCallWhitespaceStay() {
        // Kotlin's trim drops U+001C..U+001F; the spec keeps them, so a post of one is something.
        assertEquals(1, postLength("\u001F"))
        assertTrue(canPost("\u001F"))
    }

    @Test
    fun postsAndPhotoDescriptionsAreCountedInCodePoints() {
        val emoji = "🍺"
        assertEquals(POST_MAX, postLength(emoji.repeat(POST_MAX)))
        assertTrue(canPost(emoji.repeat(POST_MAX)), "2000 emoji are 2000 characters, not 4000")
        assertFalse(canPost(emoji.repeat(POST_MAX + 1)))
        assertEquals(ALT_MAX, altLength(emoji.repeat(ALT_MAX)), "a photo's description too")
    }
}
