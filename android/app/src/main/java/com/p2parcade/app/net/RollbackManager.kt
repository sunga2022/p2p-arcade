package com.p2parcade.app.net

import com.p2parcade.app.emu.EmulatorCore

/**
 * GGPO-style Rollback Netcode manager.
 *
 * Keeps a ring buffer of serialized emulator states and per-frame input history
 * up to [maxRollbackFrames]. Whenever confirmed remote inputs arrive that differ
 * from earlier predictions, rolls back to the saved snapshot and re-simulates
 * silently (suppressAudio = true) up to the current frame.
 */
class RollbackManager(
    private val core: EmulatorCore,
    private val engine: P2PNetplayEngine,
    private val localRole: Int, // 1 = P1, 2 = P2
    private val inputDelay: Int = 2,
    private val maxRollbackFrames: Int = 8
) {
    private val ringSize = maxRollbackFrames + 4
    private val statesBeforeFrame = arrayOfNulls<ByteArray>(ringSize)
    private val localInputs = IntArray(ringSize)
    private val usedRemoteInputs = IntArray(ringSize)
    private val frameNumbers = IntArray(ringSize) { -1 }

    var currentFrame: Int = 0
        private set
    var rollbackCount: Int = 0
        private set

    private var lastConfirmedRemoteInput = 0
    private var lastConfirmedFrame = -1

    fun tick(rawLocalInput: Int) {
        // 1) Check for mispredictions in the rollback window
        val earliestCheck = (currentFrame - maxRollbackFrames).coerceAtLeast(0)
        var rollbackTarget = -1

        for (f in earliestCheck until currentFrame) {
            val confirmed = engine.getConfirmedRemoteInput(f) ?: break
            lastConfirmedFrame = maxOf(lastConfirmedFrame, f)
            lastConfirmedRemoteInput = confirmed

            val slot = f % ringSize
            if (frameNumbers[slot] == f && usedRemoteInputs[slot] != confirmed) {
                rollbackTarget = f
                break
            }
        }

        // 2) Perform silent rollback & re-simulation if needed
        if (rollbackTarget >= 0) {
            val targetSlot = rollbackTarget % ringSize
            val snapshot = statesBeforeFrame[targetSlot]
            if (snapshot != null && snapshot.isNotEmpty()) {
                core.loadState(snapshot)
                rollbackCount++

                for (f in rollbackTarget until currentFrame) {
                    val slot = f % ringSize
                    statesBeforeFrame[slot] = core.saveState()
                    val localIn = localInputs[slot]
                    val remoteIn = engine.getConfirmedRemoteInput(f) ?: lastConfirmedRemoteInput
                    usedRemoteInputs[slot] = remoteIn

                    val (p1, p2) = pairInputs(localIn, remoteIn)
                    core.stepFrame(p1, p2, suppressAudio = true)
                }
            }
        }

        // 3) Schedule local input with small inputDelay and transmit over P2P
        val sendFrame = currentFrame + inputDelay
        engine.sendLocalInput(sendFrame, rawLocalInput)
        localInputs[sendFrame % ringSize] = rawLocalInput

        // 4) Save state before advancing currentFrame
        val curSlot = currentFrame % ringSize
        statesBeforeFrame[curSlot] = core.saveState()
        frameNumbers[curSlot] = currentFrame

        val localForNow = if (currentFrame < inputDelay) 0 else localInputs[curSlot]
        val confirmedNow = engine.getConfirmedRemoteInput(currentFrame)
        val remoteForNow = if (confirmedNow != null) {
            lastConfirmedRemoteInput = confirmedNow
            lastConfirmedFrame = maxOf(lastConfirmedFrame, currentFrame)
            confirmedNow
        } else {
            // Predict remote continues previous input
            lastConfirmedRemoteInput
        }
        usedRemoteInputs[curSlot] = remoteForNow

        val (p1, p2) = pairInputs(localForNow, remoteForNow)
        core.stepFrame(p1, p2, suppressAudio = false)
        currentFrame++
    }

    private fun pairInputs(localIn: Int, remoteIn: Int): Pair<Int, Int> {
        return if (localRole == 1) Pair(localIn, remoteIn) else Pair(remoteIn, localIn)
    }
}
