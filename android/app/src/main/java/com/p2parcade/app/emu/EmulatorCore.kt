package com.p2parcade.app.emu

import android.graphics.Canvas

/**
 * Abstraction for any deterministic 60fps arcade core (built-in prototype or FBNeo libretro).
 * Supports saveState/loadState and audio suppression during GGPO rollback re-simulation.
 */
interface EmulatorCore {
    fun reset()
    fun stepFrame(p1Input: Int, p2Input: Int, suppressAudio: Boolean = false)
    fun render(canvas: Canvas, width: Int, height: Int)
    fun saveState(): ByteArray
    fun loadState(state: ByteArray)
    fun destroy()
}
