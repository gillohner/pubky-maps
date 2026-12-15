package to.pubky.maps.android

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasContentDescription
import to.pubky.maps.ui.SHEET_HANDLE

/** What a sheet's handle says of its stop: at its lowest, between, and at its top. */
internal const val COLLAPSED = "Collapsed"
internal const val HALF_OPEN = "Half open"
internal const val OPEN = "Open"

/** The handle of the sheet on screen, while it says [state] ([COLLAPSED], [HALF_OPEN], [OPEN]). */
internal fun SemanticsNodeInteractionsProvider.sheetHandle(state: String): SemanticsNodeInteraction =
    onNode(hasContentDescription(SHEET_HANDLE) and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state))
