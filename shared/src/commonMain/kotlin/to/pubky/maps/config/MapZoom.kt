package to.pubky.maps.config

/**
 * Whether this map zoom has reached [minZoom], compared in 32 bits as MapLibre compares a layer's
 * `minzoom`. A flight to zoom 14 can come to rest at 13.999999998: the map draws its zoom 14 layers
 * there, so the app has to ask for their places too.
 */
internal infix fun Double.reaches(minZoom: Number): Boolean = toFloat() >= minZoom.toFloat()
