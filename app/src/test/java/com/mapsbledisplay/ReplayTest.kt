package com.mapsbledisplay

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplayTest {
    @Test fun navigationSwitchedOffSendsNothing() =
        assertEquals(null, Replay.navigation("turn-left|50 m|B6", navigation = false, navEnd = true))

    @Test fun endScreenSwitchedOffGoesStraightToWaiting() =
        assertEquals("clear||", Replay.navigation("end||", navigation = true, navEnd = false))

    @Test fun allOnSendsUnchanged() =
        assertEquals("end||", Replay.navigation("end||", navigation = true, navEnd = true))

    @Test fun withoutNavigationTheTestIsCleared() = assertEquals("clear||", Replay.afterTest(null))

    @Test fun finishedNavigationIsNotShownAgain() = assertEquals("clear||", Replay.afterTest("end||"))

    @Test fun runningNavigationComesBack() =
        assertEquals("turn-left|50 m|B6", Replay.afterTest("turn-left|50 m|B6"))
}
