package app.toque.core

import app.toque.core.machine.JobKind
import app.toque.core.machine.JobState
import app.toque.core.machine.KneadGuard
import app.toque.core.machine.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KneadGuardTest {
    @Test fun twoTwoMinuteKneadsAllowedThenThirdBlocked() {
        val g = KneadGuard()
        var now = 1_000_000L

        assertTrue(g.checkStart(120_000L, now).allowed)
        g.recordRunning(120_000L, now)

        assertTrue(g.checkStart(120_000L, now).allowed)
        g.recordRunning(120_000L, now)

        val block60 = g.checkStart(60_000L, now)
        assertFalse(block60.allowed)
        assertEquals(150_000L, block60.waitMs)

        val block120 = g.checkStart(120_000L, now)
        assertFalse(block120.allowed)
        assertEquals(300_000L, block120.waitMs)
    }

    @Test fun partialBudgetBlocksExcessAndShowsAvailable() {
        val g = KneadGuard(initialUsedMs = 180_000L, initialUpdatedAtMs = 1_000_000L)
        val ok60 = g.checkStart(60_000L, 1_000_000L)
        assertTrue(ok60.allowed)
        assertEquals(60_000L, ok60.availableMs)

        val block120 = g.checkStart(120_000L, 1_000_000L)
        assertFalse(block120.allowed)
        assertEquals(60_000L, block120.availableMs)
        assertEquals(150_000L, block120.waitMs)
    }

    @Test fun linearCooldownRecoversFullyAfterTenMinutes() {
        val g = KneadGuard(initialUsedMs = KneadGuard.MAX_KNEAD_MS, initialUpdatedAtMs = 1_000_000L)
        assertEquals(KneadGuard.MAX_KNEAD_MS / 2, g.currentUsedMs(1_000_000L + 5 * 60_000L))
        assertEquals(0L, g.currentUsedMs(1_000_000L + KneadGuard.COOLDOWN_MS))
        assertTrue(g.checkStart(120_000L, 1_000_000L + KneadGuard.COOLDOWN_MS).allowed)
    }

    @Test fun onSnapshotTracksRunningKneadAndIgnoresPausedAndOtherJobs() {
        var persistedUsed = -1L
        val g = KneadGuard { used, _ -> persistedUsed = used }
        val t0 = 5_000_000L

        // Start kneading (elapsed=0)
        g.onSnapshot(Snapshot(jobKind = JobKind.KNEAD.name, jobState = JobState.RUNNING.name, elapsedMs = 0L), t0)
        // Advance 3 s while running
        g.onSnapshot(Snapshot(jobKind = JobKind.KNEAD.name, jobState = JobState.RUNNING.name, elapsedMs = 3_000L), t0 + 3_000L)
        assertEquals(3_000L, g.currentUsedMs(t0 + 3_000L))
        // Advance another 3 s
        g.onSnapshot(Snapshot(jobKind = JobKind.KNEAD.name, jobState = JobState.RUNNING.name, elapsedMs = 6_000L), t0 + 6_000L)
        assertEquals(6_000L, g.currentUsedMs(t0 + 6_000L))
        // Pause should flush immediately and not accumulate extra time
        g.onSnapshot(Snapshot(jobKind = JobKind.KNEAD.name, jobState = JobState.PAUSED.name, elapsedMs = 6_000L), t0 + 7_000L)
        assertEquals(6_000L, persistedUsed)
        assertTrue(g.currentUsedMs(t0 + 7_000L) <= 6_000L)
        // Non-knead job should be ignored
        g.onSnapshot(Snapshot(jobKind = JobKind.MANUAL.name, jobState = JobState.RUNNING.name, elapsedMs = 20_000L), t0 + 8_000L)
        assertTrue(g.currentUsedMs(t0 + 8_000L) <= 6_000L)
    }

    @Test fun clockJumpBackwardsDoesNotUnderflow() {
        val g = KneadGuard(initialUsedMs = 120_000L, initialUpdatedAtMs = 2_000_000L)
        assertEquals(120_000L, g.currentUsedMs(1_000_000L))
        assertEquals(120_000L, g.currentUsedMs(1_000_000L))
    }
}
