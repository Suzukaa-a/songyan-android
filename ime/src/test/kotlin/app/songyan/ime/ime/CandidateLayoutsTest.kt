package app.songyan.ime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateLayoutsTest {
    private val start = 2f
    private val end = 2f
    private val gap = 0f
    private val min = 44f

    private fun row(
        widths: List<Float>,
        available: Float,
    ) = CollapsedRowLayout.layout(widths, available, start, end, gap, min)

    @Test
    fun aShortListKeepsItsOwnWidthsFromTheStartAndLeavesTheRestEmpty() {
        // Five short candidates on a 370 px row keep their natural widths instead of being stretched.
        val natural = listOf(52f, 60f, 70f, 56f, 64f)
        val result = row(natural, available = 370f)
        assertEquals(natural, result.widths)
        assertEquals(start, result.lefts[0], 0.001f)
        assertEquals(natural.sum() + start + end, result.contentWidth, 0.001f)
        assertTrue("the strip ends well before the row does", result.contentWidth < 370f)
    }

    @Test
    fun cellsTouchSoNoTapFallsBetweenTwoCandidates() {
        val result = row(listOf(52f, 60f, 70f), available = 370f)
        for (i in 1 until result.lefts.size) {
            assertEquals(result.lefts[i - 1] + result.widths[i - 1], result.lefts[i], 0.001f)
        }
    }

    @Test
    fun aListLongerThanTheRowScrollsByItsWholeWidth() {
        val natural = List(12) { 60f }
        val result = row(natural, available = 300f)
        assertEquals(natural, result.widths)
        assertEquals(12 * 60f + start + end, result.contentWidth, 0.001f)
        assertTrue("content must exceed the row so it scrolls", result.contentWidth > 300f)
    }

    @Test
    fun appendingAPageExtendsTheStripWithoutMovingWhatIsShown() {
        val first = List(5) { 50f + it }
        val more = first + List(5) { 80f }
        val before = row(first, available = 300f)
        val after = row(more, available = 300f)
        assertEquals(before.lefts, after.lefts.take(5))
        assertEquals(before.widths, after.widths.take(5))
        assertEquals(before.contentWidth + 5 * 80f, after.contentWidth, 0.001f)
    }

    @Test
    fun aSingleCharacterIsNeverNarrowerThanTheMinimum() {
        val result = row(listOf(18f, 38f, 18f), available = 200f)
        assertTrue(result.widths.all { it == min })
    }

    @Test
    fun onlyACandidateWiderThanTheWholeRowIsCut() {
        val result = row(listOf(900f, 60f), available = 300f)
        assertEquals(300f - start - end, result.widths[0], 0.001f)
        assertEquals(60f, result.widths[1], 0.001f)
    }

    @Test
    fun aConfiguredSpacingSeparatesCells() {
        val result = CollapsedRowLayout.layout(listOf(50f, 50f, 50f), 300f, start, end, gap = 6f, minWidth = min)
        assertEquals(start + 56f, result.lefts[1], 0.001f)
        assertEquals(start + 3 * 50f + 2 * 6f + end, result.contentWidth, 0.001f)
    }

    @Test
    fun anEmptyStripIsOnlyItsInsets() {
        assertEquals(start + end, row(emptyList(), available = 300f).contentWidth, 0.001f)
    }

    @Test
    fun theExpandedGridWrapsWhenARowIsFull() {
        val result =
            ExpandedFlowLayout.layout(
                listOf(100f, 100f, 100f, 100f),
                available = 250f,
                gap = 8f,
                rowHeight = 48f,
                minWidth = 40f,
            )
        val rows = result.cells.groupBy { it.top }
        assertEquals(2, rows.size)
        assertEquals(2, rows.getValue(0f).size)
        assertEquals(96f, result.contentHeight, 0.001f)
    }

    @Test
    fun aLongCandidateTakesItsOwnRowCappedToTheGrid() {
        val result =
            ExpandedFlowLayout.layout(
                listOf(60f, 900f, 60f),
                available = 300f,
                gap = 8f,
                rowHeight = 48f,
                minWidth = 40f,
            )
        assertEquals(
            3,
            result.cells
                .map { it.top }
                .toSet()
                .size,
        )
        assertEquals(300f, result.cells[1].right - result.cells[1].left, 0.001f)
    }

    @Test
    fun theGridNeverLosesACandidate() {
        val natural = List(37) { 40f + (it % 5) * 30f }
        val result = ExpandedFlowLayout.layout(natural, available = 320f, gap = 8f, rowHeight = 48f, minWidth = 40f)
        assertEquals(natural.size, result.cells.size)
        assertEquals((0 until natural.size).toList(), result.cells.map { it.index })
        assertTrue(result.cells.all { it.right <= 320f + 0.001f })
    }

    @Test
    fun onlyTheRowsInTheViewportAreVisible() {
        val result =
            ExpandedFlowLayout.layout(
                List(40) { 100f },
                available = 250f,
                gap = 8f,
                rowHeight = 48f,
                minWidth = 40f,
            )
        val shown = ExpandedFlowLayout.visible(result.cells, scroll = 96f, viewport = 100f)
        assertTrue(shown.all { it.bottom > 96f && it.top < 196f })
        assertTrue(shown.isNotEmpty())
    }

    @Test
    fun aColumnGridPlacesCellsInEqualColumnsAndWrapsRows() {
        val result =
            ExpandedFlowLayout.columns(
                count = 5,
                columns = 2,
                available = 200f,
                gap = 4f,
                rowHeight = 48f,
                rowGap = 2f,
            )
        assertEquals(98f, result.cells[0].right - result.cells[0].left, 0.001f)
        assertEquals(102f, result.cells[1].left, 0.001f)
        assertEquals(50f, result.cells[2].top, 0.001f)
        // Three rows: the gap is only between rows.
        assertEquals(3 * 48f + 2 * 2f, result.contentHeight, 0.001f)
    }

    @Test
    fun aListIsOneFullWidthColumn() {
        val result = ExpandedFlowLayout.columns(count = 3, columns = 1, available = 300f, gap = 0f, rowHeight = 48f)
        assertTrue(result.cells.all { it.left == 0f && it.right == 300f })
        assertEquals(144f, result.contentHeight, 0.001f)
    }

    @Test
    fun theFlowKeepsItsRowGap() {
        val result =
            ExpandedFlowLayout.layout(
                listOf(120f, 120f),
                available = 150f,
                gap = 0f,
                rowHeight = 48f,
                minWidth = 40f,
                rowGap = 6f,
            )
        assertEquals(54f, result.cells[1].top, 0.001f)
        assertEquals(102f, result.contentHeight, 0.001f)
    }

    // ---- inline readings beside the strip ------------------------------------------------------

    @Test
    fun fewReadingsTakeExactlyTheirOwnWidth() {
        val sections = InlineStrip.sections(listOf(50f, 60f), start = 2f, available = 360f)
        assertEquals(112f, sections.readingWidth, 0.001f)
        assertEquals(0f, sections.readingMaxScroll, 0.001f)
    }

    @Test
    fun manyReadingsAreCappedAtAThirdOfTheRowAndScrollOnTheirOwn() {
        val widths = List(8) { 50f }
        val sections = InlineStrip.sections(widths, start = 2f, available = 360f)
        assertEquals(120f, sections.readingWidth, 0.001f)
        assertEquals(2f + 8 * 50f - 120f, sections.readingMaxScroll, 0.001f)
        // The candidates keep the other two thirds and their own extent, whatever the readings need.
        val candidates = CollapsedRowLayout.layout(List(10) { 50f }, 360f - sections.readingWidth, 6f, 2f, 0f, 44f)
        assertEquals(6f + 10 * 50f + 2f, candidates.contentWidth, 0.001f)
        assertEquals(6f, candidates.lefts[0], 0.001f)
    }

    @Test
    fun twoReadingsAlwaysFitWhenAThirdIsTooNarrow() {
        val sections = InlineStrip.sections(listOf(70f, 80f, 60f), start = 2f, available = 360f)
        assertEquals(152f, sections.readingWidth, 0.001f)
    }

    @Test
    fun theReadingsNeverTakeMoreThanHalfTheRow() {
        val sections = InlineStrip.sections(listOf(150f, 150f, 60f), start = 2f, available = 360f)
        assertEquals(180f, sections.readingWidth, 0.001f)
    }

    @Test
    fun noReadingsNoSection() {
        val sections = InlineStrip.sections(emptyList(), start = 2f, available = 360f)
        assertEquals(0f, sections.readingWidth, 0.001f)
        assertEquals(0f, sections.readingMaxScroll, 0.001f)
    }

    @Test
    fun eachSectionHitTestsWithItsOwnScroll() {
        val lefts = listOf(2f, 52f, 102f, 152f)
        val widths = List(4) { 50f }
        assertEquals(1, InlineStrip.hit(60f, scroll = 0f, lefts = lefts, widths = widths))
        // Scrolled by 100 px, the same point is two cells later.
        assertEquals(3, InlineStrip.hit(60f, scroll = 100f, lefts = lefts, widths = widths))
        assertEquals(-1, InlineStrip.hit(1f, scroll = 0f, lefts = lefts, widths = widths))
        // Candidate cells start right after the hairline, in view coordinates, with a scroll of their own.
        val candidateLefts = listOf(126f, 176f)
        assertEquals(0, InlineStrip.hit(130f, scroll = 0f, lefts = candidateLefts, widths = listOf(50f, 50f)))
        assertEquals(1, InlineStrip.hit(130f, scroll = 50f, lefts = candidateLefts, widths = listOf(50f, 50f)))
    }

    @Test
    fun theExpandedFirstRowIsTheCollapsedRow() {
        val natural = listOf(52f, 20f, 70f, 56f, 500f, 64f, 90f, 60f, 80f)
        val collapsed = CollapsedRowLayout.layout(natural, 370f, start, end, 3f, min)
        val expanded =
            ExpandedFlowLayout.layout(
                natural,
                available = 370f,
                gap = 9f,
                rowHeight = 48f,
                minWidth = min,
                rowGap = 4f,
                start = start,
                end = end,
                firstRowGap = 3f,
            )
        val firstRow = expanded.cells.filter { it.top == 0f }
        assertTrue(firstRow.size >= 4)
        for (cell in firstRow) {
            assertEquals(collapsed.lefts[cell.index], cell.left, 0.001f)
            assertEquals(collapsed.widths[cell.index], cell.right - cell.left, 0.001f)
        }
        assertTrue("the rest wraps below", expanded.cells.any { it.top > 0f })
        // Later rows start at the same inset and use the user's column gap.
        val second = expanded.cells.filter { it.top > 0f }
        assertEquals(start, second.first().left, 0.001f)
    }

    @Test
    fun theExpandedRowsUnderTheStripAreATableOfEqualColumns() {
        // The strip fits three 60s in 200 (12 inset each side); the rest is a table.
        val widths = listOf(60f, 60f, 60f) + List(12) { if (it % 4 == 3) 150f else 50f }
        val result = ExpandedFlowLayout.table(widths, 300f, 48f, 44f, start = 12f, end = 12f, firstRowGap = 5f)
        val first = result.cells.filter { it.top == 0f }
        assertEquals(listOf(0, 1, 2, 3), first.map { it.index })
        val table = result.cells.filter { it.top > 0f }
        // Every cell is a whole number of equal columns and every full row reaches the edge.
        val unit = table.minOf { it.right - it.left }
        for (cell in table) {
            val spans = (cell.right - cell.left) / unit
            assertEquals(Math.round(spans).toFloat(), spans, 0.01f)
        }
        val rows = table.groupBy { it.top }.values.toList()
        for (row in rows.dropLast(1)) assertEquals(300f, row.maxOf { it.right }, 0.01f)
        assertEquals(widths.size, result.cells.size)
    }

    @Test
    fun theTableKeepsTheAppearancesGapsBelowTheStripToo() {
        // Regression: only the strip row was spaced; the rows under it touched whatever the
        // appearance's expanded spacing said.
        val widths = listOf(60f, 60f, 60f) + List(12) { if (it % 4 == 3) 150f else 50f }
        val result =
            ExpandedFlowLayout.table(
                widths,
                300f,
                48f,
                44f,
                start = 12f,
                end = 12f,
                firstRowGap = 5f,
                gap = 5f,
                rowGap = 4f,
            )
        val rows =
            result.cells
                .filter { it.top > 0f }
                .groupBy { it.top }
                .toSortedMap()
                .values
                .toList()
        assertEquals("the first table row starts one row and one gap down", 52f, rows.first().first().top, 0.01f)
        for ((upper, lower) in rows.zipWithNext()) {
            assertEquals("rows are a row gap apart", 4f, lower.first().top - upper.first().bottom, 0.01f)
        }
        for (row in rows) {
            for ((left, right) in row.sortedBy { it.left }.zipWithNext()) {
                assertEquals("cells are a column gap apart", 5f, right.left - left.right, 0.01f)
            }
        }
        for (row in rows.dropLast(
            1,
        )) {
            assertEquals("full rows still reach the edge", 300f, row.maxOf { it.right }, 0.01f)
        }
        assertEquals(widths.size, result.cells.size)
    }

    // ---- incremental 64-page tail layout equivalence, regression & benchmark -------------------

    private fun sampleWidths512(): List<Float> =
        List(512) { index ->
            when (index % 11) {
                0 -> 22f // below minWidth
                3 -> 165f // wide multi-column candidate
                7 -> 420f // wider than viewport (clamped to cap / full row)
                else -> 46f + ((index * 17) % 68).toFloat()
            }
        }

    @Test
    fun incremental64PageCollapsedStripMatchesFullLayoutBitForBit() {
        val allWidths = sampleWidths512()
        val pageSize = 8
        val available = 363f
        val startInset = 6f
        val endInset = 2f
        val cellGap = 4f
        val minWidth = 44f

        val incLefts = ArrayList<Float>(allWidths.size)
        val incWidths = ArrayList<Float>(allWidths.size)
        var nextLeft = startInset
        var contentWidth = startInset + endInset

        for (page in 0 until 64) {
            val from = page * pageSize
            val to = from + pageSize
            val tail =
                CollapsedRowLayout.append(
                    startIndex = from,
                    endIndex = to,
                    widthAt = { allWidths[it] },
                    startLeft = nextLeft,
                    available = available,
                    start = startInset,
                    end = endInset,
                    gap = cellGap,
                    minWidth = minWidth,
                )
            incLefts.addAll(tail.lefts)
            incWidths.addAll(tail.widths)
            nextLeft = tail.nextLeft
            contentWidth = tail.contentWidth

            val full =
                CollapsedRowLayout.layout(
                    intrinsic = allWidths.subList(0, to),
                    available = available,
                    start = startInset,
                    end = endInset,
                    gap = cellGap,
                    minWidth = minWidth,
                )
            assertEquals("page $page contentWidth", full.contentWidth, contentWidth, 0f)
            assertEquals("page $page lefts size", full.lefts.size, incLefts.size)
            for (i in full.lefts.indices) {
                assertEquals("page $page cell $i left", full.lefts[i], incLefts[i], 0f)
                assertEquals("page $page cell $i width", full.widths[i], incWidths[i], 0f)
            }
        }
    }

    @Test
    fun incremental64PageAdaptiveTableMatchesFullLayoutBitForBit() {
        val allWidths = sampleWidths512()
        val pageSize = 8
        val available = 360f
        val rowHeight = 48f
        val minWidth = 44f
        val startInset = 12f
        val endInset = 12f
        val firstRowGap = 5f
        val gapX = 5f
        val gapY = 4f

        for (stripRow in listOf(true, false)) {
            val incCells = ArrayList<ExpandedFlowLayout.Cell>(allWidths.size)
            var state: ExpandedFlowLayout.TableState? = null
            var contentHeight = 0f

            for (page in 0 until 64) {
                val to = (page + 1) * pageSize
                if (state == null) {
                    val result =
                        ExpandedFlowLayout.tableWithState(
                            count = to,
                            widthAt = { allWidths[it] },
                            available = available,
                            rowHeight = rowHeight,
                            minWidth = minWidth,
                            start = startInset,
                            end = endInset,
                            firstRowGap = firstRowGap,
                            stripRow = stripRow,
                            gap = gapX,
                            rowGap = gapY,
                        )
                    incCells.clear()
                    incCells.addAll(result.cells)
                    contentHeight = result.contentHeight
                    state = result.state
                } else {
                    val result =
                        ExpandedFlowLayout.appendTable(
                            state = state,
                            totalCount = to,
                            widthAt = { allWidths[it] },
                            rowHeight = rowHeight,
                            minWidth = minWidth,
                            gap = gapX,
                            rowGap = gapY,
                        )
                    while (incCells.size > result.replaceFrom) incCells.removeAt(incCells.lastIndex)
                    incCells.addAll(result.cells)
                    contentHeight = result.contentHeight
                    state = result.state
                }

                val full =
                    ExpandedFlowLayout.table(
                        intrinsic = allWidths.subList(0, to),
                        available = available,
                        rowHeight = rowHeight,
                        minWidth = minWidth,
                        start = startInset,
                        end = endInset,
                        firstRowGap = firstRowGap,
                        stripRow = stripRow,
                        gap = gapX,
                        rowGap = gapY,
                    )
                assertEquals("stripRow=$stripRow page $page contentHeight", full.contentHeight, contentHeight, 0f)
                assertEquals("stripRow=$stripRow page $page cells", full.cells, incCells)
            }
            assertTrue("stripRow=$stripRow table state stabilized", state != null)
        }
    }

    @Test
    fun incremental64PageListAndGridMatchFullLayoutBitForBit() {
        val pageSize = 8
        val available = 360f
        val gapX = 4f
        val rowHeight = 48f
        val gapY = 2f

        for (cols in listOf(1, 4)) {
            val incCells = ArrayList<ExpandedFlowLayout.Cell>(512)
            var contentHeight = 0f
            for (page in 0 until 64) {
                val from = page * pageSize
                val to = from + pageSize
                val tail = ExpandedFlowLayout.appendColumns(from, to, cols, available, gapX, rowHeight, gapY)
                incCells.addAll(tail.cells)
                contentHeight = tail.contentHeight

                val full = ExpandedFlowLayout.columns(to, cols, available, gapX, rowHeight, gapY)
                assertEquals("cols=$cols page $page contentHeight", full.contentHeight, contentHeight, 0f)
                assertEquals("cols=$cols page $page cells", full.cells, incCells)
            }
        }
    }

    @Test
    fun tailAppendMeasuresAndLaysOutOnlyNewEntriesAfterStabilization() {
        val allWidths = sampleWidths512()
        val pageSize = 8
        val available = 360f

        // 1. Collapsed strip: every tail page touches only the K new entries.
        var nextLeft = 6f
        for (page in 0 until 64) {
            val from = page * pageSize
            val to = from + pageSize
            val touched = ArrayList<Int>()
            val tail =
                CollapsedRowLayout.append(
                    startIndex = from,
                    endIndex = to,
                    widthAt = { idx ->
                        touched.add(idx)
                        allWidths[idx]
                    },
                    startLeft = nextLeft,
                    available = available,
                    start = 6f,
                    end = 2f,
                    gap = 4f,
                    minWidth = 44f,
                )
            nextLeft = tail.nextLeft
            assertEquals("collapsed page $page must touch only new entries", (from until to).toList(), touched)
            assertEquals("collapsed page $page allocates only K cells", pageSize, tail.lefts.size)
        }

        // 2. Expanded ADAPTIVE: once stabilized, touches only the last partial row + K new entries.
        var state: ExpandedFlowLayout.TableState? = null
        var stabilizedPage = -1
        for (page in 0 until 64) {
            val from = page * pageSize
            val to = from + pageSize
            val touched = ArrayList<Int>()
            if (state == null) {
                val res =
                    ExpandedFlowLayout.tableWithState(
                        count = to,
                        widthAt = { idx ->
                            touched.add(idx)
                            allWidths[idx]
                        },
                        available = available,
                        rowHeight = 48f,
                        minWidth = 44f,
                        start = 12f,
                        end = 12f,
                        firstRowGap = 5f,
                        stripRow = true,
                        gap = 5f,
                        rowGap = 4f,
                    )
                state = res.state
                if (state != null) stabilizedPage = page
            } else {
                val prevStart = state.lastRowStartEntry
                val maxPartialRow = state.columns
                val res =
                    ExpandedFlowLayout.appendTable(
                        state = state,
                        totalCount = to,
                        widthAt = { idx ->
                            touched.add(idx)
                            allWidths[idx]
                        },
                        rowHeight = 48f,
                        minWidth = 44f,
                        gap = 5f,
                        rowGap = 4f,
                    )
                state = res.state
                assertEquals((prevStart until to).toList(), touched)
                assertTrue(
                    "adaptive page $page touched ${touched.size} > $pageSize + $maxPartialRow",
                    touched.size <= pageSize + maxPartialRow,
                )
                assertTrue("adaptive page $page must not rebuild from 0", prevStart >= from - maxPartialRow)
            }
        }
        assertTrue("adaptive table must stabilize within first few pages", stabilizedPage in 1..3)

        // 3. Expanded LIST and GRID: each tail page computes only K cells.
        for (cols in listOf(1, 4)) {
            for (page in 0 until 64) {
                val from = page * pageSize
                val to = from + pageSize
                val tail = ExpandedFlowLayout.appendColumns(from, to, cols, available, 4f, 48f, 2f)
                assertEquals("cols=$cols page $page allocates only K cells", pageSize, tail.cells.size)
            }
        }
    }

    @Test
    fun incrementalLayoutBenchmark64Pages() {
        val allWidths = sampleWidths512()
        val pageSize = 8
        val pageCount = 64
        val available = 360f

        fun runCollapsedFull(): Long {
            var ops = 0L
            for (p in 0 until pageCount) {
                val to = (p + 1) * pageSize
                val res = CollapsedRowLayout.layout(allWidths.subList(0, to), available, 6f, 2f, 4f, 44f)
                ops += res.lefts.size
            }
            return ops
        }

        fun runCollapsedInc(): Long {
            var ops = 0L
            var nextLeft = 6f
            for (p in 0 until pageCount) {
                val from = p * pageSize
                val to = from + pageSize
                val res =
                    CollapsedRowLayout.append(from, to, { allWidths[it] }, nextLeft, available, 6f, 2f, 4f, 44f)
                nextLeft = res.nextLeft
                ops += res.lefts.size
            }
            return ops
        }

        fun runAdaptiveFull(): Long {
            var ops = 0L
            for (p in 0 until pageCount) {
                val to = (p + 1) * pageSize
                val res =
                    ExpandedFlowLayout.table(
                        allWidths.subList(0, to),
                        available,
                        48f,
                        44f,
                        12f,
                        12f,
                        5f,
                        true,
                        5f,
                        4f,
                    )
                ops += res.cells.size
            }
            return ops
        }

        fun runAdaptiveInc(): Long {
            var ops = 0L
            var state: ExpandedFlowLayout.TableState? = null
            for (p in 0 until pageCount) {
                val to = (p + 1) * pageSize
                if (state == null) {
                    val res =
                        ExpandedFlowLayout.tableWithState(
                            to,
                            { allWidths[it] },
                            available,
                            48f,
                            44f,
                            12f,
                            12f,
                            5f,
                            true,
                            5f,
                            4f,
                        )
                    state = res.state
                    ops += res.cells.size
                } else {
                    val res = ExpandedFlowLayout.appendTable(state, to, { allWidths[it] }, 48f, 44f, 5f, 4f)
                    state = res.state
                    ops += res.cells.size
                }
            }
            return ops
        }

        fun runGridFull(): Long {
            var ops = 0L
            for (p in 0 until pageCount) {
                val to = (p + 1) * pageSize
                ops += ExpandedFlowLayout.columns(to, 4, available, 4f, 48f, 2f).cells.size
            }
            return ops
        }

        fun runGridInc(): Long {
            var ops = 0L
            for (p in 0 until pageCount) {
                val from = p * pageSize
                val to = from + pageSize
                ops += ExpandedFlowLayout.appendColumns(from, to, 4, available, 4f, 48f, 2f).cells.size
            }
            return ops
        }

        val collapsedFullOps = runCollapsedFull()
        val collapsedIncOps = runCollapsedInc()
        val adaptiveFullOps = runAdaptiveFull()
        val adaptiveIncOps = runAdaptiveInc()
        val gridFullOps = runGridFull()
        val gridIncOps = runGridInc()

        // Deterministic O(P * K) vs O(P^2 * K) cell operation assertions.
        assertEquals(16640L, collapsedFullOps)
        assertEquals(512L, collapsedIncOps)
        assertEquals(16640L, adaptiveFullOps)
        assertTrue("adaptive inc ops ($adaptiveIncOps) << full ($adaptiveFullOps)", adaptiveIncOps < 900L)
        assertEquals(16640L, gridFullOps)
        assertEquals(512L, gridIncOps)

        // Warmup then measure repeatable JVM timings.
        val iterations = 100
        repeat(20) {
            runCollapsedFull()
            runCollapsedInc()
            runAdaptiveFull()
            runAdaptiveInc()
            runGridFull()
            runGridInc()
        }

        fun timeMs(block: () -> Unit): Double {
            val t0 = System.nanoTime()
            repeat(iterations) { block() }
            return (System.nanoTime() - t0) / 1_000_000.0
        }

        val cFull = timeMs { runCollapsedFull() }
        val cInc = timeMs { runCollapsedInc() }
        val aFull = timeMs { runAdaptiveFull() }
        val aInc = timeMs { runAdaptiveInc() }
        val gFull = timeMs { runGridFull() }
        val gInc = timeMs { runGridInc() }

        println(
            "CandidateLayouts 64x8 benchmark ($iterations iters):\n" +
                "  COLLAPSED: full=${String.format("%.2f", cFull)}ms ($collapsedFullOps cells), " +
                "inc=${String.format("%.2f", cInc)}ms ($collapsedIncOps cells), " +
                "speedup=${String.format("%.2f", cFull / cInc.coerceAtLeast(0.001))}x\n" +
                "  ADAPTIVE:  full=${String.format("%.2f", aFull)}ms ($adaptiveFullOps cells), " +
                "inc=${String.format("%.2f", aInc)}ms ($adaptiveIncOps cells), " +
                "speedup=${String.format("%.2f", aFull / aInc.coerceAtLeast(0.001))}x\n" +
                "  GRID:      full=${String.format("%.2f", gFull)}ms ($gridFullOps cells), " +
                "inc=${String.format("%.2f", gInc)}ms ($gridIncOps cells), " +
                "speedup=${String.format("%.2f", gFull / gInc.coerceAtLeast(0.001))}x",
        )
    }
}
