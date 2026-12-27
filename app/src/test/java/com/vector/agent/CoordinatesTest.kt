package com.vector.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoordinatesTest {
    @Test fun slidersSayHowFarTheyAre() {
        assertEquals(48, percent(48f, 0f, 100f))
        assertEquals(25, percent(-5f, -10f, 10f))
        assertEquals(100, percent(900f, 0f, 100f))
        assertEquals(null, percent(1f, 5f, 5f))
        assertEquals(null, percent(1f, 9f, 5f))
        assertEquals(null, percent(Float.NaN, 0f, 100f))
        assertEquals(null, percent(1f, 0f, Float.NaN))
        assertEquals(null, percent(Float.POSITIVE_INFINITY, 0f, Float.POSITIVE_INFINITY))
    }

    private val seen = Observation(ScreenContent("app", emptyList(), null), 1080, 2400, 706, 1568, null, null)

    @Test fun scalesImagePixelsToTheScreen() {
        assertEquals(540 to 1200, Prompt.toScreen(353.0 to 784.0, seen, CoordStyle.PIXELS))
        assertEquals(1079 to 2399, Prompt.toScreen(706.0 to 1568.0, seen, CoordStyle.PIXELS))
        assertNull(Prompt.toScreen(900.0 to 100.0, seen, CoordStyle.PIXELS))
    }

    @Test fun scalesTheThousandGridToTheScreen() {
        assertEquals(540 to 600, Prompt.toScreen(500.0 to 250.0, seen, CoordStyle.THOUSANDTHS))
        assertNull(Prompt.toScreen(500.0 to 1001.0, seen, CoordStyle.THOUSANDTHS))
        assertNull(Prompt.toScreen(-1.0 to 10.0, seen, CoordStyle.THOUSANDTHS))
    }
}
