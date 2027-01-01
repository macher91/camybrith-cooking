package app.toque.core

import app.toque.core.machine.JobState
import app.toque.core.machine.Snapshot
import app.toque.core.recipes.GuidedSession
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidedSessionTest {

    private fun sampleRecipe(): Recipe = Recipe(
        id = "tm-test",
        title = "Soup",
        steps = listOf(
            Step(text = "Mix", machine = StepMachine(StepProgram.MANUAL, seconds = 30, speed = 4)),
            Step(text = "", machine = StepMachine(StepProgram.MANUAL, seconds = 60, speed = 2)),
            Step(text = "Serve"),
        ),
    )

    @Test fun navigatesAndRestoresDoneAndReviewedSteps() {
        val s = GuidedSession(sampleRecipe(), startStep = 1, doneSteps = setOf(0), reviewedSteps = setOf(0, 1))
        assertEquals(1, s.index)
        assertEquals(setOf(0), s.done)
        assertEquals(setOf(0, 1), s.reviewed)
        assertFalse(s.go(-1))
        assertFalse(s.go(3))
        assertTrue(s.go(2))
        assertEquals(2, s.index)
        s.markReviewed(2)
        assertTrue(2 in s.reviewed)
    }

    @Test fun singleStepLaunchFinishAndAutoAdvance() {
        val s = GuidedSession(sampleRecipe())
        val pair = s.jobForStep(0, chainSteps = false)
        assertNotNull(pair)
        assertEquals(1, pair!!.second)
        s.markLaunched(0, 1)
        assertTrue(s.ownsJob(Snapshot(jobActive = true, jobState = JobState.RUNNING.name)))

        val action = s.onJobFinished(chainSteps = false)
        assertNotNull(action)
        assertEquals(0, action!!.finishedStep)
        assertFalse(action.autoChain)
        assertEquals(1_500L, action.delayMs)
        assertTrue(0 in s.done)
        assertEquals(-1, s.launchedStep)

        assertTrue(s.completeAutoAdvance(action))
        assertEquals(1, s.index)
    }

    @Test fun chainedSeriesAdvancesAcrossPhasesAndMarksDone() {
        val s = GuidedSession(sampleRecipe())
        val pair = s.jobForStep(0, chainSteps = true)
        assertNotNull(pair)
        assertEquals(2, pair!!.second)
        s.markLaunched(0, 2)

        assertTrue(s.onSnapshot(Snapshot(jobActive = true, jobState = JobState.RUNNING.name, phaseIndex = 1)))
        assertEquals(1, s.index)
        assertTrue(0 in s.done)
        assertTrue(1 in s.reviewed)

        val action = s.onJobFinished(chainSteps = true)
        assertNotNull(action)
        assertEquals(1, action!!.finishedStep)
        assertEquals(setOf(0, 1), s.done)
        assertTrue(s.completeAutoAdvance(action))
        assertEquals(2, s.index)
    }

    @Test fun externalStopClearsLaunchState() {
        val s = GuidedSession(sampleRecipe())
        s.markLaunched(0, 1)
        assertFalse(s.onSnapshot(Snapshot(jobActive = false)))
        assertEquals(-1, s.launchedStep)
        assertNull(s.onJobFinished(chainSteps = true))
    }
}
