package com.vector.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoordinatesTest {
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
