package com.p2parcade.app.input

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.p2parcade.app.emu.ArcadeInput
import kotlin.math.abs

/**
 * Represents a single physical input binding: either a KeyEvent keyCode
 * (including BUTTON_A..R2, BUTTON_1..16, DPAD_*, keyboard keys)
 * or a MotionEvent analog/hat/trigger axis direction.
 */
sealed class InputBinding {
    data class Key(val keyCode: Int) : InputBinding() {
        override fun serialize(): String = "KEY:$keyCode"
        override fun displayName(): String {
            val raw = KeyEvent.keyCodeToString(keyCode)
            return raw.removePrefix("KEYCODE_").replace("BUTTON_", "BTN ")
        }
    }

    data class Axis(val axis: Int, val positive: Boolean) : InputBinding() {
        override fun serialize(): String = "AXIS:$axis:${if (positive) "+" else "-"}"
        override fun displayName(): String {
            val axisName = MotionEvent.axisToString(axis).removePrefix("AXIS_")
            return "$axisName ${if (positive) "+" else "-"}"
        }
    }

    abstract fun serialize(): String
    abstract fun displayName(): String

    companion object {
        fun deserialize(raw: String?): InputBinding? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(":")
            return when (parts.getOrNull(0)) {
                "KEY" -> parts.getOrNull(1)?.toIntOrNull()?.let { Key(it) }
                "AXIS" -> {
                    val axis = parts.getOrNull(1)?.toIntOrNull() ?: return null
                    val pos = parts.getOrNull(2) == "+"
                    Axis(axis, pos)
                }
                else -> null
            }
        }
    }
}

/**
 * Universal Android Gamepad Manager supporting 98%+ of Bluetooth/USB controllers:
 * Xbox, PlayStation (DS4/DualSense), Nintendo Switch Pro, 8BitDo, Flydigi, Beitong,
 * Gamesir, GP2040-CE / Hitbox, and generic HID USB arcade sticks.
 */
class GamepadManager(context: Context) {

    companion object {
        private const val PREF_NAME = "p2p_arcade_gamepad"
        private const val KEY_DEADZONE = "deadzone_pct"
        private const val KEY_AUTO_HIDE_TOUCH = "auto_hide_touch"
        private const val KEY_FORCE_HIDE_TOUCH = "force_hide_touch"
        private const val KEY_LEFT_STICK_ENABLED = "left_stick_enabled"

        val TRACKED_AXES = intArrayOf(
            MotionEvent.AXIS_HAT_X,
            MotionEvent.AXIS_HAT_Y,
            MotionEvent.AXIS_X,
            MotionEvent.AXIS_Y,
            MotionEvent.AXIS_Z,
            MotionEvent.AXIS_RZ,
            MotionEvent.AXIS_LTRIGGER,
            MotionEvent.AXIS_RTRIGGER,
            MotionEvent.AXIS_BRAKE,
            MotionEvent.AXIS_GAS
        )

        fun getConnectedGamepads(): List<String> {
            val names = mutableListOf<String>()
            for (id in InputDevice.getDeviceIds()) {
                val dev = InputDevice.getDevice(id) ?: continue
                if (dev.isVirtual) continue
                val src = dev.sources
                val isPad = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                    (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                if (isPad) {
                    names.add(dev.name ?: "USB/BT Gamepad #$id")
                }
            }
            return names
        }

        fun isGamepadOrKeyboardEvent(event: KeyEvent): Boolean {
            val code = event.keyCode
            if (code == KeyEvent.KEYCODE_BACK ||
                code == KeyEvent.KEYCODE_HOME ||
                code == KeyEvent.KEYCODE_VOLUME_UP ||
                code == KeyEvent.KEYCODE_VOLUME_DOWN ||
                code == KeyEvent.KEYCODE_POWER
            ) {
                return false
            }
            return true
        }
    }

    private val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val bindings = mutableMapOf<Int, InputBinding>()

    // Live hardware state masks (separated so key + axis don't overwrite each other)
    private var keyStateMask = 0
    private var axisStateMask = 0

    var deadzonePercent: Int
        get() = prefs.getInt(KEY_DEADZONE, 35).coerceIn(15, 60)
        set(value) { prefs.edit().putInt(KEY_DEADZONE, value.coerceIn(15, 60)).apply() }

    var autoHideTouchWhenGamepad: Boolean
        get() = prefs.getBoolean(KEY_AUTO_HIDE_TOUCH, true)
        set(value) { prefs.edit().putBoolean(KEY_AUTO_HIDE_TOUCH, value).apply() }

    var forceHideTouchControls: Boolean
        get() = prefs.getBoolean(KEY_FORCE_HIDE_TOUCH, false)
        set(value) { prefs.edit().putBoolean(KEY_FORCE_HIDE_TOUCH, value).apply() }

    var leftStickAsDpad: Boolean
        get() = prefs.getBoolean(KEY_LEFT_STICK_ENABLED, true)
        set(value) { prefs.edit().putBoolean(KEY_LEFT_STICK_ENABLED, value).apply() }

    init {
        loadBindings()
    }

    fun loadBindings() {
        bindings.clear()
        val defaults = defaultUniversalBindings()
        for (action in ArcadeInput.ALL_ACTIONS) {
            val saved = InputBinding.deserialize(prefs.getString(action.prefKey, null))
            bindings[action.bit] = saved ?: defaults[action.bit]!!
        }
    }

    fun getBinding(bit: Int): InputBinding? = bindings[bit]

    fun setBinding(bit: Int, binding: InputBinding) {
        bindings[bit] = binding
        val meta = ArcadeInput.ALL_ACTIONS.firstOrNull { it.bit == bit } ?: return
        prefs.edit().putString(meta.prefKey, binding.serialize()).apply()
    }

    fun applyDefaultUniversalPreset() {
        val map = defaultUniversalBindings()
        val ed = prefs.edit()
        for (action in ArcadeInput.ALL_ACTIONS) {
            val b = map[action.bit]!!
            bindings[action.bit] = b
            ed.putString(action.prefKey, b.serialize())
        }
        ed.apply()
    }

    fun applySixButtonFighterPreset() {
        val map = mapOf(
            ArcadeInput.UP to InputBinding.Key(KeyEvent.KEYCODE_DPAD_UP),
            ArcadeInput.DOWN to InputBinding.Key(KeyEvent.KEYCODE_DPAD_DOWN),
            ArcadeInput.LEFT to InputBinding.Key(KeyEvent.KEYCODE_DPAD_LEFT),
            ArcadeInput.RIGHT to InputBinding.Key(KeyEvent.KEYCODE_DPAD_RIGHT),
            // 街霸 / 格斗 6 键布局: X/Y/R1 = 轻中重拳, A/B/R2 = 轻中重脚
            ArcadeInput.BTN_A to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_X),
            ArcadeInput.BTN_B to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_Y),
            ArcadeInput.BTN_C to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_R1),
            ArcadeInput.BTN_D to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_A),
            ArcadeInput.BTN_E to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_B),
            ArcadeInput.BTN_F to InputBinding.Axis(MotionEvent.AXIS_RTRIGGER, true),
            ArcadeInput.COIN to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_SELECT),
            ArcadeInput.START to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_START)
        )
        val ed = prefs.edit()
        for (action in ArcadeInput.ALL_ACTIONS) {
            val b = map[action.bit]!!
            bindings[action.bit] = b
            ed.putString(action.prefKey, b.serialize())
        }
        ed.apply()
    }

    private fun defaultUniversalBindings(): Map<Int, InputBinding> = mapOf(
        ArcadeInput.UP to InputBinding.Key(KeyEvent.KEYCODE_DPAD_UP),
        ArcadeInput.DOWN to InputBinding.Key(KeyEvent.KEYCODE_DPAD_DOWN),
        ArcadeInput.LEFT to InputBinding.Key(KeyEvent.KEYCODE_DPAD_LEFT),
        ArcadeInput.RIGHT to InputBinding.Key(KeyEvent.KEYCODE_DPAD_RIGHT),
        ArcadeInput.BTN_A to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_A),
        ArcadeInput.BTN_B to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_B),
        ArcadeInput.BTN_C to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_X),
        ArcadeInput.BTN_D to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_Y),
        ArcadeInput.BTN_E to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_L1),
        ArcadeInput.BTN_F to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_R1),
        ArcadeInput.COIN to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_SELECT),
        ArcadeInput.START to InputBinding.Key(KeyEvent.KEYCODE_BUTTON_START)
    )

    fun getCombinedMask(): Int = keyStateMask or axisStateMask

    fun clearLiveState() {
        keyStateMask = 0
        axisStateMask = 0
    }

    /**
     * Processes a hardware KeyEvent. Returns true if consumed by any bound action
     * (or standard keyboard fallback for emulator testing).
     */
    fun onKeyEvent(event: KeyEvent): Boolean {
        if (!isGamepadOrKeyboardEvent(event)) return false
        val pressed = event.action == KeyEvent.ACTION_DOWN
        val released = event.action == KeyEvent.ACTION_UP
        if (!pressed && !released) return false

        val code = event.keyCode
        var matchedBits = 0

        // 1) Check explicit custom bindings
        for ((bit, binding) in bindings) {
            if (binding is InputBinding.Key && binding.keyCode == code) {
                matchedBits = matchedBits or bit
            }
        }

        // 2) Universal fallback for common generic USB sticks (BUTTON_1..6) & WASD keyboard
        if (matchedBits == 0) {
            matchedBits = when (code) {
                KeyEvent.KEYCODE_W -> ArcadeInput.UP
                KeyEvent.KEYCODE_S -> ArcadeInput.DOWN
                KeyEvent.KEYCODE_A -> ArcadeInput.LEFT
                KeyEvent.KEYCODE_D -> ArcadeInput.RIGHT
                KeyEvent.KEYCODE_J, KeyEvent.KEYCODE_BUTTON_1 -> ArcadeInput.BTN_A
                KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_BUTTON_2 -> ArcadeInput.BTN_B
                KeyEvent.KEYCODE_U, KeyEvent.KEYCODE_BUTTON_3 -> ArcadeInput.BTN_C
                KeyEvent.KEYCODE_I, KeyEvent.KEYCODE_BUTTON_4 -> ArcadeInput.BTN_D
                KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_BUTTON_5 -> ArcadeInput.BTN_E
                KeyEvent.KEYCODE_L, KeyEvent.KEYCODE_BUTTON_6 -> ArcadeInput.BTN_F
                KeyEvent.KEYCODE_BUTTON_7, KeyEvent.KEYCODE_BUTTON_L2 -> ArcadeInput.COIN
                KeyEvent.KEYCODE_BUTTON_8, KeyEvent.KEYCODE_BUTTON_R2 -> ArcadeInput.START
                else -> 0
            }
        }

        if (matchedBits == 0) return false
        keyStateMask = if (pressed) {
            keyStateMask or matchedBits
        } else {
            keyStateMask and matchedBits.inv()
        }
        return true
    }

    /**
     * Processes a MotionEvent from joystick/gamepad (HAT D-Pad, Left Stick, L2/R2 Triggers, etc.).
     */
    fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val isJoystick = (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
            (event.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        if (!isJoystick || event.action != MotionEvent.ACTION_MOVE) return false

        val dz = deadzonePercent / 100f
        var mask = 0

        // 1) HAT D-Pad (almost all Xbox / PS / Switch / 8BitDo / GP2040-CE controllers use HAT)
        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        if (hatX <= -0.5f) mask = mask or ArcadeInput.LEFT
        if (hatX >= 0.5f) mask = mask or ArcadeInput.RIGHT
        if (hatY <= -0.5f) mask = mask or ArcadeInput.UP
        if (hatY >= 0.5f) mask = mask or ArcadeInput.DOWN

        // 2) Left analog stick (if enabled)
        if (leftStickAsDpad) {
            val lx = event.getAxisValue(MotionEvent.AXIS_X)
            val ly = event.getAxisValue(MotionEvent.AXIS_Y)
            if (lx <= -dz) mask = mask or ArcadeInput.LEFT
            if (lx >= dz) mask = mask or ArcadeInput.RIGHT
            if (ly <= -dz) mask = mask or ArcadeInput.UP
            if (ly >= dz) mask = mask or ArcadeInput.DOWN
        }

        // 3) Custom Axis bindings (e.g., L2/R2 analog triggers bound to E/F/Coin/Start)
        for ((bit, binding) in bindings) {
            if (binding is InputBinding.Axis) {
                val v = event.getAxisValue(binding.axis)
                val triggered = if (binding.positive) v >= dz else v <= -dz
                if (triggered) {
                    mask = mask or bit
                }
            }
        }

        axisStateMask = mask
        return true
    }

    /**
     * Helper for KeyConfigActivity: captures the strongest active axis from a MotionEvent
     * when the user is binding a button/direction.
     */
    fun captureAxisBinding(event: MotionEvent): InputBinding.Axis? {
        val isJoystick = (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
            (event.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        if (!isJoystick) return null

        var bestAxis = -1
        var bestVal = 0f
        for (axis in TRACKED_AXES) {
            val v = event.getAxisValue(axis)
            if (abs(v) > 0.65f && abs(v) > abs(bestVal)) {
                bestVal = v
                bestAxis = axis
            }
        }
        return if (bestAxis >= 0) InputBinding.Axis(bestAxis, bestVal > 0f) else null
    }
}
