package to.pubky.maps.routing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TabLineTest {
    private val tab = 120f
    private val min = 24f

    @Test
    fun theLineIsAsWideAsThePickedTabsIconAndWordAndCentredUnderIt() {
        // At the largest font "Car" with its icon is 75 wide: the line spans all of it, not 48.
        assertEquals(22.5f to 75f, tabLine(0f, listOf(75f, 80f, 85f), tab, min))
        assertEquals(257.5f to 85f, tabLine(2f, listOf(75f, 80f, 85f), tab, min))
    }

    @Test
    fun aNarrowTabStillGetsTheShortestLineAndAWideOneNoMoreThanTheTab() {
        assertEquals(48f to min, tabLine(0f, listOf(10f, 80f, 85f), tab, min))
        assertEquals(120f to tab, tabLine(1f, listOf(75f, 200f, 85f), tab, min))
        // A tab not measured yet (0) draws the shortest line, not none.
        assertEquals(48f to min, tabLine(0f, listOf(0f, 0f, 0f), tab, min))
    }

    @Test
    fun onTheWayBetweenTwoTabsTheWidthGoesFromOnesToTheOthers() {
        val (start, width) = tabLine(0.5f, listOf(60f, 80f, 85f), tab, min)
        assertEquals(70f, width)
        assertEquals(120f - 35f, start)
    }

    @Test
    fun aSpringPastTheEndTabKeepsTheEndTabsWidthAndGoesOnSliding() {
        val (pastEnd, endWidth) = tabLine(2.05f, listOf(75f, 80f, 85f), tab, min)
        assertEquals(85f, endWidth)
        assertEquals(tab * 2.55f - 42.5f, pastEnd, 0.01f)
        val (beforeStart, startWidth) = tabLine(-0.05f, listOf(75f, 80f, 85f), tab, min)
        assertEquals(75f, startWidth)
        assertEquals(tab * 0.45f - 37.5f, beforeStart, 0.01f)
    }

    @Test
    fun planModeTabsKeepsEqualInlineSlotsWhenEveryTabFitsInAQuarter() {
        val plan =
            planModeTabs(
                availableWidthPx = 400,
                inlineContentWidthsPx = listOf(45, 49, 54, 69),
                stackedContentWidthsPx = listOf(23, 27, 32, 47),
                preferStacked = false,
            )
        assertEquals(false, plan.stacked)
        assertEquals(1, plan.rows.size)
        assertEquals(listOf(100, 100, 100, 100), plan.rows.single().map { it.widthPx })
        assertEquals(listOf(0, 100, 200, 300), plan.rows.single().map { it.startPx })
    }

    @Test
    fun planModeTabsDistributesSpareSpaceWhenOneInlineLabelExceedsAQuarter() {
        // 232 / 4 = 58 < 69, yet 45 + 49 + 54 + 69 = 217 <= 232: fits on one inline row with +3..4 px each.
        val plan =
            planModeTabs(
                availableWidthPx = 232,
                inlineContentWidthsPx = listOf(45, 49, 54, 69),
                stackedContentWidthsPx = listOf(23, 27, 32, 47),
                preferStacked = false,
            )
        assertEquals(false, plan.stacked)
        assertEquals(1, plan.rows.size)
        val slots = plan.rows.single()
        assertEquals(listOf(49, 53, 58, 72), slots.map { it.widthPx })
        assertEquals(232, slots.sumOf { it.widthPx })
    }

    @Test
    fun planModeTabsStacksWhenInlineSumExceedsWidthOrLargeFontIsPreferred() {
        // Long translated labels at 1x font exceed 232 inline, so stacking fits on one row with >= 48 px targets.
        val translated =
            planModeTabs(
                availableWidthPx = 232,
                inlineContentWidthsPx = listOf(52, 68, 66, 90),
                stackedContentWidthsPx = listOf(30, 46, 44, 68),
                preferStacked = false,
                minSlotWidthPx = 48,
            )
        assertEquals(true, translated.stacked)
        assertEquals(1, translated.rows.size)
        assertEquals(listOf(53, 53, 53, 73), translated.rows.single().map { it.widthPx })

        // Short labels alongside a wide label wrap to two rows when enforcing 48 px minimum targets overflows one row.
        val wrapsForTouchTarget =
            planModeTabs(
                availableWidthPx = 232,
                inlineContentWidthsPx = listOf(40, 40, 40, 120),
                stackedContentWidthsPx = listOf(24, 24, 24, 96),
                preferStacked = false,
                minSlotWidthPx = 48,
            )
        assertEquals(true, wrapsForTouchTarget.stacked)
        assertEquals(2, wrapsForTouchTarget.rows.size)
        assertTrue(wrapsForTouchTarget.rows.flatten().all { it.widthPx >= 48 })

        // Compact 360 dp phone at 200 % font: 312 / 4 = 78 < 88, stacked sum 248 <= 312 fits on one row.
        val compactLarge =
            planModeTabs(
                availableWidthPx = 312,
                inlineContentWidthsPx = listOf(80, 86, 96, 122),
                stackedContentWidthsPx = listOf(46, 52, 62, 88),
                preferStacked = true,
                minSlotWidthPx = 48,
            )
        assertEquals(true, compactLarge.stacked)
        assertEquals(1, compactLarge.rows.size)
        assertEquals(listOf(64, 68, 77, 103), compactLarge.rows.single().map { it.widthPx })
    }

    @Test
    fun planModeTabsWrapsIntoTwoStackedRowsWhenSingleRowOverflows() {
        val plan =
            planModeTabs(
                availableWidthPx = 232,
                inlineContentWidthsPx = listOf(80, 86, 96, 122),
                stackedContentWidthsPx = listOf(46, 52, 62, 88),
                preferStacked = true,
                minSlotWidthPx = 48,
            )
        assertEquals(true, plan.stacked)
        assertEquals(2, plan.rows.size)
        assertEquals(listOf(0, 1), plan.rows[0].map { it.modeIndex })
        assertEquals(listOf(2, 3), plan.rows[1].map { it.modeIndex })
        assertEquals(listOf(116, 116), plan.rows[0].map { it.widthPx })
        assertEquals(listOf(116, 116), plan.rows[1].map { it.widthPx })
    }

    @Test
    fun planModeTabsHandlesZeroAndExtremeNarrowWidths() {
        val zero = planModeTabs(0, listOf(45, 49, 54, 69), listOf(23, 27, 32, 47), preferStacked = false, minSlotWidthPx = 48)
        assertEquals(1, zero.rows.size)
        assertEquals(listOf(0, 0, 0, 0), zero.rows.single().map { it.widthPx })

        val extreme = planModeTabs(120, listOf(80, 86, 96, 122), listOf(46, 52, 62, 88), preferStacked = true, minSlotWidthPx = 48)
        assertEquals(2, extreme.rows.size)
        assertEquals(120, extreme.rows[0].sumOf { it.widthPx })
        assertEquals(120, extreme.rows[1].sumOf { it.widthPx })
    }

    @Test
    fun planModeTabsKeepsTabGapBeforeCountingOneRowAsFitting() {
        // At ~298 dp and 200 % font (availableWidth = 250), stacked labels sum to 248 <= 250 without a gap,
        // leaving almost no breathing room; with a 4 px gap per tab (total 264 > 250), they wrap to two rows.
        val stacked = listOf(46, 52, 62, 88)
        val wrapsWithGap =
            planModeTabs(
                availableWidthPx = 250,
                inlineContentWidthsPx = listOf(80, 86, 96, 122),
                stackedContentWidthsPx = stacked,
                preferStacked = true,
                minSlotWidthPx = 48,
                tabGapPx = 4,
            )
        assertEquals(true, wrapsWithGap.stacked)
        assertEquals(2, wrapsWithGap.rows.size)

        // At 264 px (exact sum with 4 px gap per tab), one row fits with at least 4 px spare in every slot.
        val fitsWithGap =
            planModeTabs(
                availableWidthPx = 264,
                inlineContentWidthsPx = listOf(80, 86, 96, 122),
                stackedContentWidthsPx = stacked,
                preferStacked = true,
                minSlotWidthPx = 48,
                tabGapPx = 4,
            )
        assertEquals(true, fitsWithGap.stacked)
        assertEquals(1, fitsWithGap.rows.size)
        assertEquals(listOf(50, 56, 66, 92), fitsWithGap.rows.single().map { it.widthPx })
        fitsWithGap.rows.single().forEach { slot ->
            assertTrue(slot.widthPx >= slot.contentWidthPx + 4, "slot ${slot.modeIndex} missing 4 px gap: $slot")
        }

        // Equal quarters are bypassed when content + gap exceeds a quarter (400 / 4 = 100 < 98 + 4).
        val unequalByGap =
            planModeTabs(
                availableWidthPx = 400,
                inlineContentWidthsPx = listOf(45, 49, 54, 98),
                stackedContentWidthsPx = listOf(23, 27, 32, 76),
                preferStacked = false,
                minSlotWidthPx = 48,
                tabGapPx = 4,
            )
        assertEquals(false, unequalByGap.stacked)
        assertEquals(1, unequalByGap.rows.size)
        assertTrue(
            unequalByGap.rows
                .single()
                .last()
                .widthPx >= 102,
        )
    }

    @Test
    fun slotTabLineTracksUnequalCentersAndWidths() {
        val slots =
            listOf(
                ModeTabSlot(modeIndex = 0, startPx = 0, widthPx = 49, contentWidthPx = 45),
                ModeTabSlot(modeIndex = 1, startPx = 49, widthPx = 53, contentWidthPx = 49),
                ModeTabSlot(modeIndex = 2, startPx = 102, widthPx = 58, contentWidthPx = 54),
                ModeTabSlot(modeIndex = 3, startPx = 160, widthPx = 72, contentWidthPx = 69),
            )
        val widths = listOf(45f, 49f, 54f, 69f)
        // Transit (index 3): center = 160 + 36 = 196, width = 69 -> start = 161.5
        val (transitStart, transitWidth) = tabLine(3f, slots, widths, min)
        assertEquals(161.5f, transitStart, 0.01f)
        assertEquals(69f, transitWidth, 0.01f)

        // Halfway between Walk (center 131, width 54) and Transit (center 196, width 69)
        val (midStart, midWidth) = tabLine(2.5f, slots, widths, min)
        assertEquals(61.5f, midWidth, 0.01f)
        assertEquals(163.5f - 61.5f / 2f, midStart, 0.01f)

        // Second-row subset where modeIndex != list position, plus zero-width slot clamping.
        val rowTwo =
            listOf(
                ModeTabSlot(modeIndex = 2, startPx = 0, widthPx = 100, contentWidthPx = 62),
                ModeTabSlot(modeIndex = 3, startPx = 100, widthPx = 132, contentWidthPx = 88),
            )
        val fourWidths = listOf(46f, 52f, 62f, 88f)
        val (rowTwoTransitStart, rowTwoTransitWidth) = tabLine(1f, rowTwo, fourWidths, min)
        assertEquals(88f, rowTwoTransitWidth, 0.01f)
        assertEquals(166f - 44f, rowTwoTransitStart, 0.01f)

        val zeroSlots = listOf(ModeTabSlot(modeIndex = 0, startPx = 0, widthPx = 0, contentWidthPx = 0))
        assertEquals(0f to 0f, tabLine(0f, zeroSlots, listOf(0f), min))
    }
}
