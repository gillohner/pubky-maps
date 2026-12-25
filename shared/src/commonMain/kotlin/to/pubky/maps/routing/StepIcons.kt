package to.pubky.maps.routing

import androidx.compose.ui.graphics.vector.ImageVector
import to.pubky.maps.ui.AppIcons

/** The mode's icon on its tab. */
internal val TravelMode.icon: ImageVector
    get() =
        when (this) {
            TravelMode.Car -> AppIcons.Car
            TravelMode.Bike -> AppIcons.Bike
            TravelMode.Walk -> AppIcons.Walk
            TravelMode.Transit -> AppIcons.Train
        }

/** The icon of a route step. */
internal val Turn.icon: ImageVector
    get() =
        when (this) {
            Turn.Depart -> AppIcons.TripOrigin

            Turn.Straight -> AppIcons.Straight

            Turn.SlightLeft -> AppIcons.TurnSlightLeft

            Turn.Left -> AppIcons.TurnLeft

            Turn.SharpLeft -> AppIcons.TurnSharpLeft

            Turn.UTurnLeft -> AppIcons.UTurnLeft

            Turn.SlightRight -> AppIcons.TurnSlightRight

            Turn.Right -> AppIcons.TurnRight

            Turn.SharpRight -> AppIcons.TurnSharpRight

            Turn.UTurnRight -> AppIcons.UTurnRight

            Turn.KeepLeft -> AppIcons.ForkLeft

            Turn.KeepRight -> AppIcons.ForkRight

            Turn.Merge -> AppIcons.Merge

            // Anticlockwise, as in the countries the app is made for first (traffic on the right).
            Turn.Roundabout -> AppIcons.Roundabout

            Turn.Ferry -> AppIcons.Ferry

            Turn.Arrive -> AppIcons.Place
        }

/**
 * The icon of a step of these directions' route: its [turn]'s, but the arrival of a route swapped back
 * to the user's position is their location (the icon of My location and of the search's "Your location" row), not the
 * place's pin, as the place is where that route starts. A route back to a chosen start arrives at a
 * place's pin. Every route's start keeps the ring ([AppIcons.TripOrigin]), as Google Maps' trip
 * origin: the start's icon says where the route begins, the end's what the user arrives at.
 */
internal fun Directions.stepIcon(turn: Turn): ImageVector {
    val endsAtUser = reversed && from == null
    return if (turn == Turn.Arrive && endsAtUser) AppIcons.MyLocation else turn.icon
}
