package to.pubky.maps.routing

/** Launches device voice recognition and hands the recognized query text to [onResult]. */
fun interface VoiceQueryInput {
    fun launch(onResult: (String) -> Unit)
}
