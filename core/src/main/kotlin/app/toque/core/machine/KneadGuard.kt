package app.toque.core.machine

/**
 * Compteur thermique logiciel pour le pétrissage (comme sur l'appli Monsieur Cuisine Smart) :
 * accumule la durée réelle de pétrissage (max 4 min) et récupère linéairement à l'arrêt
 * (10 min de repos pour un refroidissement complet). Protège le moteur avant le déclenchement
 * de la sécurité matérielle de la base (erreur 7).
 */
class KneadGuard(
    initialUsedMs: Long = 0L,
    initialUpdatedAtMs: Long = 0L,
    private val onPersist: (usedMs: Long, updatedAtMs: Long) -> Unit = { _, _ -> },
) {
    data class Check(
        val allowed: Boolean,
        val usedMs: Long,
        val availableMs: Long,
        val waitMs: Long,
    )

    private var usedMs: Long = initialUsedMs.coerceIn(0L, MAX_KNEAD_MS)
    private var updatedAtMs: Long = initialUpdatedAtMs
    private var lastKneadElapsedMs: Long = -1L
    private var lastPersistedUsedMs: Long = usedMs
    private var lastPersistedAtMs: Long = initialUpdatedAtMs

    @Synchronized
    fun currentUsedMs(nowMs: Long): Long {
        if (usedMs <= 0L) return 0L
        if (updatedAtMs <= 0L || nowMs <= updatedAtMs) {
            if (nowMs < updatedAtMs) updatedAtMs = nowMs
            return usedMs
        }
        val elapsed = nowMs - updatedAtMs
        val cooled = (elapsed * MAX_KNEAD_MS) / COOLDOWN_MS
        return (usedMs - cooled).coerceIn(0L, MAX_KNEAD_MS)
    }

    @Synchronized
    fun recordRunning(deltaMs: Long, nowMs: Long) {
        if (deltaMs <= 0L) return
        usedMs = (usedMs + deltaMs).coerceIn(0L, MAX_KNEAD_MS)
        updatedAtMs = nowMs
    }

    /** Met à jour le compteur à partir du flux de [Snapshot] (~10 Hz). */
    @Synchronized
    fun onSnapshot(s: Snapshot, nowMs: Long) {
        val kneadingRunning = s.kind == JobKind.KNEAD && s.state == JobState.RUNNING
        if (kneadingRunning) {
            if (lastKneadElapsedMs in 0L until s.elapsedMs) {
                val delta = (s.elapsedMs - lastKneadElapsedMs).coerceAtMost(5_000L)
                recordRunning(delta, nowMs)
                if (usedMs - lastPersistedUsedMs >= 5_000L || nowMs - lastPersistedAtMs >= 5_000L) {
                    persistNow(nowMs)
                }
            } else if (lastKneadElapsedMs < 0L) {
                // Début d'un nouveau cycle : fige le refroidissement accumulé jusque-là.
                usedMs = currentUsedMs(nowMs)
                updatedAtMs = nowMs
            }
            lastKneadElapsedMs = s.elapsedMs
        } else {
            val wasTracking = lastKneadElapsedMs >= 0L
            if (s.kind != JobKind.KNEAD || s.state != JobState.PAUSED) {
                lastKneadElapsedMs = -1L
            }
            if (wasTracking && (usedMs != lastPersistedUsedMs || updatedAtMs != lastPersistedAtMs)) {
                persistNow(nowMs)
            }
        }
    }

    @Synchronized
    fun checkStart(requestedMs: Long, nowMs: Long): Check {
        val req = requestedMs.coerceAtLeast(1_000L)
        val cur = currentUsedMs(nowMs)
        if (cur != usedMs) {
            usedMs = cur
            updatedAtMs = nowMs
            if (cur == 0L && lastPersistedUsedMs != 0L) persistNow(nowMs)
        }
        val avail = (MAX_KNEAD_MS - cur).coerceAtLeast(0L)
        if (cur < MAX_KNEAD_MS && req <= avail) {
            return Check(allowed = true, usedMs = cur, availableMs = avail, waitMs = 0L)
        }
        val excess = (req - avail).coerceAtLeast(1_000L)
        val rawWait = (excess * COOLDOWN_MS + MAX_KNEAD_MS - 1L) / MAX_KNEAD_MS
        val roundedWait = ((rawWait + 999L) / 1_000L) * 1_000L
        return Check(allowed = false, usedMs = cur, availableMs = avail, waitMs = roundedWait)
    }

    private fun persistNow(nowMs: Long) {
        lastPersistedUsedMs = usedMs
        lastPersistedAtMs = updatedAtMs.takeIf { it > 0L } ?: nowMs
        onPersist(usedMs, lastPersistedAtMs)
    }

    companion object {
        /** Durée maximale cumulée de pétrissage avant refroidissement (4 min). */
        const val MAX_KNEAD_MS = 4 * 60_000L
        /** Durée d'arrêt nécessaire pour un refroidissement complet (10 min). */
        const val COOLDOWN_MS = 10 * 60_000L
    }
}
