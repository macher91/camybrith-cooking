package app.toque.core.recipes

import app.toque.core.i18n.tr
import app.toque.core.machine.JobKind
import app.toque.core.machine.JobSpec
import app.toque.core.machine.JobState
import app.toque.core.machine.SafetyPolicy
import app.toque.core.machine.Snapshot

/**
 * État d'une recette guidée en cours, indépendant des vues Android : il survit aux changements
 * d'onglet, au retour sur la fiche recette et aux reconstructions d'Activity.
 */
class GuidedSession(
    val recipe: Recipe,
    startStep: Int = 0,
    doneSteps: Set<Int> = emptySet(),
    reviewedSteps: Set<Int> = emptySet(),
) {
    var index: Int = startStep.coerceIn(0, maxOf(0, recipe.steps.size - 1))
        private set
    val done: MutableSet<Int> = HashSet(doneSteps)
    val reviewed: MutableSet<Int> = HashSet(reviewedSteps)
    var launchedStep: Int = -1
        private set
    var launchedCount: Int = 1
        private set
    var seenPhase: Int = -1
        private set
    var hotBlendOk: Boolean = false

    data class FinishAction(val finishedStep: Int, val autoChain: Boolean, val delayMs: Long)

    fun go(i: Int): Boolean {
        if (i < 0 || i >= recipe.steps.size) return false
        index = i
        return true
    }

    fun markReviewed(step: Int = index) {
        reviewed += step
    }

    fun markLaunched(first: Int, count: Int) {
        launchedStep = first
        launchedCount = count
        seenPhase = 0
    }

    fun clearLaunch() {
        launchedStep = -1
        launchedCount = 1
        seenPhase = -1
    }

    fun hasRunningJob(s: Snapshot): Boolean = launchedStep >= 0 && s.jobActive

    fun ownsJob(s: Snapshot): Boolean =
        hasRunningJob(s) && index >= launchedStep && index < launchedStep + launchedCount

    /**
     * L'étape [i] continue directement la précédente : un réglage machine seul (pas de texte
     * à suivre, pas de pesée), après une autre étape machine. Le Turbo reste toujours à l'appui.
     */
    fun continues(i: Int): Boolean {
        val s = recipe.steps.getOrNull(i) ?: return false
        val m = s.machine ?: return false
        val prev = recipe.steps.getOrNull(i - 1)?.machine ?: return false
        return m.program != StepProgram.TURBO && prev.program != StepProgram.TURBO && s.weigh == null &&
            (s.text.isBlank() || s.text == m.summary) && m.violations().isEmpty()
    }

    /** Nombre d'étapes qui s'enchaîneront après l'étape [i]. */
    fun chainLength(i: Int): Int {
        var n = 0
        while (continues(i + n + 1)) n++
        return n
    }

    /**
     * Réglages enchaînés à partir de [first], réunis en un seul programme (une phase par étape) :
     * la machine passe directement au réglage suivant, sans arrêt ni nouvel appui. Uniquement
     * des réglages manuels avec le même accessoire ; sinon les étapes s'enchaînent une à une.
     */
    fun series(first: Int, chainSteps: Boolean): JobSpec? {
        if (!chainSteps) return null
        val n = chainLength(first)
        if (n == 0) return null
        val machines = (first..first + n).map { recipe.steps[it].machine ?: return null }
        if (machines.any { it.program != StepProgram.MANUAL || it.accessory != machines[0].accessory }) return null
        val phases = machines.map { it.toJob("", hotBlendOk)?.phases?.singleOrNull() ?: return null }
        val spec = JobSpec(
            kind = JobKind.MANUAL,
            label = tr("Étapes %d à %d · %s", first + 1, first + n + 1, recipe.title),
            phases = phases,
            totalMs = phases.sumOf { it.durationMs },
            cyclic = false,
            accessory = machines[0].accessory,
            hotBlendConfirmed = hotBlendOk,
        )
        return spec.takeIf { SafetyPolicy.checkJob(it, null).isEmpty() }
    }

    fun jobForStep(first: Int, chainSteps: Boolean): Pair<JobSpec, Int>? {
        val m = recipe.steps.getOrNull(first)?.machine ?: return null
        val chained = series(first, chainSteps)
        val job = chained ?: m.toJob(tr("Étape %d · %s", first + 1, recipe.title), hotBlendConfirmed = hotBlendOk) ?: return null
        val count = chained?.phases?.size ?: 1
        return job to count
    }

    /** Met à jour l'étape en cours lors d'une série enchaînée. Retourne vrai si l'étape affichée a changé. */
    fun onSnapshot(s: Snapshot): Boolean {
        if (launchedStep >= 0 && !s.jobActive) {
            clearLaunch()
            return false
        }
        val running = launchedStep >= 0 && s.jobActive
        if (running && launchedCount > 1 && s.phaseIndex != seenPhase &&
            s.state != JobState.FINISHED && s.state != JobState.ABORTED) {
            seenPhase = s.phaseIndex
            val current = launchedStep + s.phaseIndex.coerceIn(0, launchedCount - 1)
            for (k in launchedStep until current) done += k
            reviewed += current
            if (current != index) {
                index = current
                return true
            }
        }
        return false
    }

    fun onJobFinished(chainSteps: Boolean): FinishAction? {
        if (launchedStep < 0) return null
        val finished = (launchedStep + launchedCount - 1).coerceIn(0, maxOf(0, recipe.steps.size - 1))
        for (k in launchedStep..finished) done += k
        clearLaunch()
        index = finished
        val chain = chainSteps && continues(finished + 1)
        return FinishAction(finished, chain, if (chain) 400L else 1_500L)
    }

    fun completeAutoAdvance(action: FinishAction): Boolean {
        if (index != action.finishedStep || index >= recipe.steps.size - 1) return false
        if (action.autoChain) reviewed += action.finishedStep + 1
        index = action.finishedStep + 1
        return true
    }
}
