package com.p2parcade.app.emu

/**
 * 16-bit deterministic arcade input bitmask shared across local play,
 * P2P UDP packets, and future FBNeo libretro core mapping.
 */
object ArcadeInput {
    const val UP = 1 shl 0
    const val DOWN = 1 shl 1
    const val LEFT = 1 shl 2
    const val RIGHT = 1 shl 3
    const val BTN_A = 1 shl 4
    const val BTN_B = 1 shl 5
    const val BTN_C = 1 shl 6
    const val BTN_D = 1 shl 7
    const val COIN = 1 shl 8
    const val START = 1 shl 9
}
