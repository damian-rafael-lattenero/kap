package kap

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.fail

/**
 * In `raceN` a racer's cancellation is terminal for the whole race — its KDoc
 * says so, and unlike `race` (the hedge, pinned by EdgeCaseStressTest) there is
 * no recovery from it. An inner `withTimeout` must end the race instead of
 * letting a slower fallback win.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RaceTerminalCancellationTest {

    @Test
    fun `raceN is terminal when a racer hits its own timeout`() = runTest {
        try {
            raceN(
                Kap { withTimeout(10) { delay(10_000); "slow" } },
                Kap { delay(100); "fallback" },
            ).evalGraph()
            fail("expected the racer's timeout to end the race")
        } catch (e: TimeoutCancellationException) {
            // the documented terminal outcome
        }
    }
}
