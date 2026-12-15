package to.pubky.maps.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.routing.GuidanceBanner
import to.pubky.maps.routing.GuidanceBar
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.VoiceSwitch
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.SidePanelMinWidth
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.sidePanelWidth

/**
 * The parts of the app the guidance screen names as missing: every one but routing, which the banner
 * itself says when a new route cannot be had ("No new route", "Can't reach routing").
 */
internal fun missingWhileGuiding(missing: Set<ServicePart>): Set<ServicePart> = missing - ServicePart.Routing

/**
 * The map while a route guides the user, as Google Maps' and CoMaps' navigation: the next step's
 * banner on top (the missing parts of the app named under it), the time left and **End** in a bar at
 * the bottom, and over the bar the credits chip at the start and the round buttons at the end: the
 * voice's switch where the phone can speak, and over it **Re-centre** once the user moved the map.
 * No search bar, Layers or compass; nothing fades while the user looks around. On a wide screen the
 * banner and the bar keep the side panel's width at the start, so the map ahead of the user stays in
 * view, with the credits beside the bar and the buttons at the screen's end.
 *
 * It is composed whether a route guides or not ([guidance] null): the banner slides in from the top
 * and the bar from the bottom when guidance starts, and out again when it ends, showing what they
 * last said meanwhile.
 */
@Composable
internal fun GuidanceOverlay(
    guidance: GuidanceUi?,
    attribution: List<AttributionLink>,
    missing: Set<ServicePart>,
    snackbarHostState: SnackbarHostState,
    onOpenMapData: () -> Unit,
) {
    // What guidance last showed, for the banner and the bar while they leave.
    var kept by remember { mutableStateOf(guidance) }
    if (guidance != null) kept = guidance
    val ui = guidance ?: kept ?: return
    val guiding = guidance != null
    if (guiding) StatusBarScrim()
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(MapControlMargin),
    ) {
        val wide = maxWidth >= SidePanelMinWidth
        val panelWidth = sidePanelWidth(maxWidth)
        val width = if (wide) Modifier.width(panelWidth) else Modifier.fillMaxWidth()
        AnimatedVisibility(
            visible = guiding,
            modifier = Modifier.align(Alignment.TopStart).then(width),
            enter = slideInVertically(Motion.spatial()) { -it } + fadeIn(Motion.effects()),
            exit = slideOutVertically(Motion.spatial()) { -it } + fadeOut(Motion.effectsFast()),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                GuidanceBanner(ui)
                val parts = missingWhileGuiding(missing)
                if (parts.isNotEmpty()) DegradedBanner(parts)
            }
        }
        AnimatedVisibility(
            visible = guiding,
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(),
            enter = slideInVertically(Motion.spatial()) { it } + fadeIn(Motion.effects()),
            exit = slideOutVertically(Motion.spatial()) { it } + fadeOut(Motion.effectsFast()),
        ) {
            Column {
                // One host at a time: while the bar leaves, the map's own shows the messages again.
                if (guiding) {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = MapButtonGap),
                    )
                }
                val buttons: @Composable () -> Unit = {
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(MapButtonGap)) {
                        AnimatedVisibility(
                            visible = !ui.following,
                            enter = scaleIn(Motion.spatialFast(), initialScale = 0.8f) + fadeIn(Motion.effects()),
                            exit = scaleOut(Motion.spatialFast(), targetScale = 0.8f) + fadeOut(Motion.effectsFast()),
                        ) {
                            MapButton(icon = AppIcons.Navigation, contentDescription = "Re-centre", onClick = ui.onRecenter, tinted = true)
                        }
                        ui.voice?.let { VoiceSwitch(it, ui.onVoiceChange) }
                    }
                }
                val credits: @Composable () -> Unit = { CreditsChip(attribution, onClick = onOpenMapData) }
                if (wide) {
                    // The bar at the start, the credits beside it on the screen's bottom line, the buttons at the end.
                    Row(verticalAlignment = Alignment.Bottom) {
                        GuidanceBar(ui, width)
                        Spacer(Modifier.width(MapControlMargin))
                        credits()
                        Spacer(Modifier.weight(1f))
                        buttons()
                    }
                } else {
                    Row(Modifier.fillMaxWidth().padding(bottom = MapButtonGap), verticalAlignment = Alignment.Bottom) {
                        Box(Modifier.weight(1f)) { credits() }
                        Spacer(Modifier.width(MapButtonGap))
                        buttons()
                    }
                    GuidanceBar(ui)
                }
            }
        }
    }
}
