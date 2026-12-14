package to.pubky.maps.account

import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.AppSettings.AddServerResult
import to.pubky.maps.config.Service
import kotlin.test.Test
import kotlin.test.assertEquals

class PubkyPassportTest {
    private val link =
        "pubkyauth://signin_grant?caps=/pub/social/v1/tags/:rw,/priv/pubky.maps/:rw" +
            "&relay=https://httprelay.pubky.app/inbox/&secret=Ab_c-9&x-source=Pubky%20Maps&cid=pubky.maps"

    @Test
    fun theLinkGoesIntoTheAuthorizePagesFragmentEncodedOnce() {
        assertEquals(
            "https://passport.pubky.app/authorize#d=pubkyauth%3A%2F%2Fsignin_grant%3Fcaps%3D%2Fpub%2Fsocial%2Fv1%2Ftags%2F%3Arw" +
                "%2C%2Fpriv%2Fpubky.maps%2F%3Arw%26relay%3Dhttps%3A%2F%2Fhttprelay.pubky.app%2Finbox%2F%26secret%3DAb_c-9" +
                "%26x-source%3DPubky%2520Maps%26cid%3Dpubky.maps",
            passportAuthorizeUrl("https://passport.pubky.app", link),
        )
    }

    @Test
    fun anOriginWithATrailingSlashGetsNoSecondOne() {
        assertEquals(
            passportAuthorizeUrl("https://passport.staging.pubky.app", link),
            passportAuthorizeUrl("https://passport.staging.pubky.app/", link).also {
                assertEquals("https://passport.staging.pubky.app/authorize#d=pubkyauth%3A%2F%2F", it.take(65))
            },
        )
    }

    @Test
    fun encodingIsJavaScriptsEncodeUriComponent() {
        assertEquals("AZaz09-_.!~*'()", encodeUriComponent("AZaz09-_.!~*'()"))
        assertEquals("%20%2B%26%3D%23%3F%2F%25", encodeUriComponent(" +&=#?/%"))
        assertEquals("%C3%BC%E2%82%AC", encodeUriComponent("ü€"))
    }

    @Test
    fun passportOpensOnTheFirstAddressOfTheUsersList() {
        assertEquals("https://passport.pubky.app", passportOrigin(null), "settings not read yet: the built-in list")
        val added = AppSettings().withServerAdded(Service.Passport, "https://passport.staging.pubky.app") as AddServerResult.Added
        assertEquals("https://passport.pubky.app", passportOrigin(added.settings))
        val moved = added.settings.withServerMoved(Service.Passport, "https://passport.staging.pubky.app", -1)
        assertEquals("https://passport.staging.pubky.app", passportOrigin(moved))
    }
}
