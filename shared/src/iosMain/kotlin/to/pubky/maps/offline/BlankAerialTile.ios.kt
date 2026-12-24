package to.pubky.maps.offline

import to.pubky.maps.config.AerialBorderColor

actual fun filterAerialTileBorder(
    bytes: ByteArray,
    borderColor: AerialBorderColor,
): AerialTileFilter = AerialTileFilter.Keep
