package to.pubky.maps.android

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech
import org.w3c.dom.Element
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.GuidanceSpeechEffect
import to.pubky.maps.map.MapScreen
import to.pubky.maps.routing.AndroidSpeaker
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.Speaker
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.routing.VoiceQueryInput
import to.pubky.maps.ui.PubkyMapsTheme
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guidance's voice: the speech engine says each prompt in turn as navigation guidance, music turned
 * down meanwhile; a phone that cannot speak English gets no voice; the app may see the engines; the
 * round switch over the guidance bar turns it off and on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class GuidanceVoiceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val audio = shadowOf(context.getSystemService(AudioManager::class.java))

    private fun speaker(
        englishVoice: Boolean = true,
        status: Int = TextToSpeech.SUCCESS,
    ): Pair<Speaker?, ShadowTextToSpeech> {
        var ready: Speaker? = null
        AndroidSpeaker(context) { ready = it }
        val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        if (englishVoice) ShadowTextToSpeech.addLanguageAvailability(Locale.US)
        engine.onInitListener.onInit(status)
        return ready to engine
    }

    @Test
    fun promptsAreSaidOneAfterTheOtherAsNavigationWhileOtherSoundIsTurnedDown() {
        val (speaker, engine) = speaker()
        assertNotNull(speaker)
        speaker!!.say("Drive north.")
        speaker.say("In 300 meters, turn right onto Museumstrasse.")
        assertEquals(listOf("Drive north.", "In 300 meters, turn right onto Museumstrasse."), engine.spokenTextList)
        assertEquals(TextToSpeech.QUEUE_ADD, engine.queueMode)
        assertEquals(Locale.US, engine.currentLanguage)
        val focus = audio.lastAudioFocusRequest.audioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, focus.focusGain)
        assertEquals(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, focus.audioAttributes.usage)
        // The other sound comes back once both are said, not between them.
        engine.utteranceProgressListener.onDone("guidance-0-1")
        assertNull(audio.lastAbandonedAudioFocusRequest)
        engine.utteranceProgressListener.onDone("guidance-0-2")
        assertEquals(focus, audio.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun aPhoneWithoutAnEnglishVoiceOrASpeechEngineHasNoVoice() {
        assertNull(speaker(englishVoice = false).first)
        assertNull(speaker(status = TextToSpeech.ERROR).first)
    }

    @Test
    fun stoppingSilencesThePromptsAndGivesTheSoundBack() {
        val (speaker, engine) = speaker()
        val manager = context.getSystemService(AudioManager::class.java)
        speaker!!.say("Turn left onto Rudolf-Brun-Brücke.")
        val first = audio.lastAudioFocusRequest
        speaker.stop()
        val focus = audio.lastAbandonedAudioFocusRequest
        assertNotNull(focus)
        // A sentence said after it takes the sound again.
        speaker.say("Turn right onto Seilergraben.")
        assertEquals("Turn right onto Seilergraben.", engine.lastSpokenText)
        assertNotSame(first, audio.lastAudioFocusRequest)
        // The engine's late report of the stopped sentence does not give the sound back under the new one.
        val other = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).build()
        manager.abandonAudioFocusRequest(other)
        engine.utteranceProgressListener.onStop("guidance-0-1", true)
        assertSame(other, audio.lastAbandonedAudioFocusRequest)
        engine.utteranceProgressListener.onDone("guidance-1-2")
        assertSame(focus, audio.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun theAppMaySeeTheSpeechEngines() {
        // From Android 11 TextToSpeech finds no engine unless the manifest asks to see them.
        val queries = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val actions = queries.getElementsByTagName("queries").item(0).childNodes
        val names =
            (0 until actions.length)
                .map { actions.item(it) }
                .filterIsInstance<Element>()
                .filter { it.tagName == "intent" }
                .flatMap { intent ->
                    val children = intent.getElementsByTagName("action")
                    (0 until children.length).map { (children.item(it) as Element).getAttribute("android:name") }
                }
        assertTrue(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE in names)
        assertTrue(RecognizerIntent.ACTION_RECOGNIZE_SPEECH in names)
    }

    @Test
    fun androidVoiceQueryInputIgnoresActivityNotFoundWhenLaunching() {
        val pm = shadowOf(context.packageManager)
        val recognizerIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        val info =
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = "com.example.speech"
                        name = "com.example.speech.RecognizerActivity"
                    }
            }
        pm.addResolveInfoForIntent(recognizerIntent, info)
        var voiceInput: VoiceQueryInput? = null
        compose.setContent {
            voiceInput = rememberAndroidVoiceQueryInput()
        }
        compose.waitForIdle()
        assertNotNull(voiceInput)
        val input = voiceInput!!
        // Enable activity checking and drop the recognizer after resolution so launch throws ActivityNotFoundException.
        shadowOf(context).checkActivities(true)
        pm.removeResolveInfosForIntent(recognizerIntent, "com.example.speech")
        var called = false
        input.launch { called = true }
        assertEquals(false, called)
    }

    private fun show(ui: GuidanceUi) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                MapScreen(
                    attribution = emptyList(),
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    guidance = ui,
                ) {}
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun theRoundSwitchOverTheBarTurnsTheVoiceOffAndOn() {
        var voice by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                MapScreen(
                    attribution = emptyList(),
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    guidance = GuidanceFixtures.ui(voice = voice, onVoiceChange = { voice = it }),
                ) {}
            }
        }
        compose
            .onNodeWithContentDescription("Voice guidance")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertIsOn()
            .performClick()
        assertEquals(false, voice)
        compose.onNodeWithContentDescription("Voice guidance").assertIsOff().performClick()
        assertEquals(true, voice)
    }

    @Test
    fun noSwitchWhereThePhoneCannotSpeak() {
        show(GuidanceFixtures.ui(voice = null))
        compose.onNodeWithContentDescription("Voice guidance").assertDoesNotExist()
        compose.onNodeWithText("End").assertExists()
    }

    @Test
    fun uiSpeakerSpeaksFirstPromptOnceReadyWithoutWaitingForNextFix() =
        runTest(UnconfinedTestDispatcher()) {
            val origin = GeoPoint(47.3769, 8.5417)
            val mid = GeoPoint(47.3755, 8.5425)
            val dest = GeoPoint(47.3702, 8.5450)
            val route =
                Route(
                    seconds = 300.0,
                    meters = 1400.0,
                    points = listOf(origin, mid, dest),
                    steps =
                        listOf(
                            RouteStep("Drive south.", Turn.Depart, 200.0, origin, 0, seconds = 30.0),
                            RouteStep("Turn right onto Museumstrasse.", Turn.Right, 1000.0, mid, 1, seconds = 220.0),
                            RouteStep("Arrive at Kunsthaus Zurich.", Turn.Arrive, 0.0, dest, 2, seconds = 0.0),
                        ),
                )
            val directions =
                DirectionsController(
                    Routing { _, _ -> RouteAnswer.Found(route, "s") },
                    backgroundScope,
                    work = UnconfinedTestDispatcher(testScheduler),
                )
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")

            val said = mutableListOf<String>()
            val readySpeaker =
                object : Speaker {
                    override fun say(text: String) {
                        said += text
                    }

                    override fun stop() = Unit
                }
            var speaker by mutableStateOf<Speaker?>(null)
            compose.setContent {
                GuidanceSpeechEffect(
                    directions = directions,
                    useInUiSpeaker = true,
                    speaker = speaker,
                    voice = true,
                    distanceUnit = DistanceUnit.Kilometres,
                )
            }
            compose.waitForIdle()
            assertEquals(emptyList<String>(), said)

            // TTS finishes initializing after Start without another GPS fix arriving.
            compose.runOnUiThread { speaker = readySpeaker }
            compose.waitForIdle()
            assertEquals(listOf("Drive south."), said)
        }
}
