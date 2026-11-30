package com.p2parcade.app.emu

/**
 * 16-bit deterministic arcade input bitmask shared across local play,
 * P2P UDP packets, GamepadManager keybindings, and FBNeo libretro core.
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
    const val BTN_E = 1 shl 10
    const val BTN_F = 1 shl 11

    data class ActionMeta(
        val bit: Int,
        val prefKey: String,
        val label: String,
        val shortLabel: String
    )

    val ALL_ACTIONS = listOf(
        ActionMeta(UP, "bind_up", "方向 上 (UP)", "↑"),
        ActionMeta(DOWN, "bind_down", "方向 下 (DOWN)", "↓"),
        ActionMeta(LEFT, "bind_left", "方向 左 (LEFT)", "←"),
        ActionMeta(RIGHT, "bind_right", "方向 右 (RIGHT)", "→"),
        ActionMeta(BTN_A, "bind_a", "按键 A（轻拳 / 1键）", "A"),
        ActionMeta(BTN_B, "bind_b", "按键 B（中拳 / 2键）", "B"),
        ActionMeta(BTN_C, "bind_c", "按键 C（重拳 / 3键）", "C"),
        ActionMeta(BTN_D, "bind_d", "按键 D（轻脚 / 4键）", "D"),
        ActionMeta(BTN_E, "bind_e", "按键 E（中脚 / 5键）", "E"),
        ActionMeta(BTN_F, "bind_f", "按键 F（重脚 / 6键）", "F"),
        ActionMeta(COIN, "bind_coin", "投币 (COIN / SELECT)", "COIN"),
        ActionMeta(START, "bind_start", "开始 (START)", "START")
    )
}
