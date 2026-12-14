package to.pubky.maps.ui

import androidx.compose.ui.unit.dp

/**
 * The spacing steps. A screen takes its gaps and paddings from these, never from a literal of its
 * own; values between them move up to the next step.
 */
object Space {
    /** An icon to its label, a chip's inner gaps. */
    val xs = 4.dp

    /** A control to the next element, between chips. */
    val sm = 8.dp

    /** Between stacked map buttons, inside chips. */
    val md = 12.dp

    /** The screen's margin, a list row's padding, inside cards and sheets. */
    val lg = 16.dp

    /** Over a section title. */
    val xl = 24.dp

    /** Between groups on an empty or intro page. */
    val xxl = 32.dp
}

/** The shadow of a container: none on a page and inside a sheet, [raised] for what floats over the map and for sheets. */
object Elevation {
    val none = 0.dp

    /** The search bar, the round buttons, floating cards, sheets and side panels. */
    val raised = 3.dp

    /** Only a row while it is dragged. */
    val dragged = 6.dp
}

/** The smallest side of anything tappable. */
val TouchTarget = 48.dp
