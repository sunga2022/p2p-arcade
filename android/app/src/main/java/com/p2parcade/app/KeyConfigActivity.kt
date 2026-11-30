package com.p2parcade.app

import android.graphics.Color
import android.hardware.input.InputManager
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.p2parcade.app.databinding.ActivityKeyConfigBinding
import com.p2parcade.app.emu.ArcadeInput
import com.p2parcade.app.input.GamepadManager
import com.p2parcade.app.input.InputBinding

class KeyConfigActivity : AppCompatActivity(), InputManager.InputDeviceListener {

    private lateinit var binding: ActivityKeyConfigBinding
    private lateinit var gamepadManager: GamepadManager
    private lateinit var inputManager: InputManager

    private var listeningAction: ArcadeInput.ActionMeta? = null
    private val valueViews = mutableMapOf<Int, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityKeyConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)

        gamepadManager = GamepadManager(this)
        inputManager = getSystemService(INPUT_SERVICE) as InputManager

        binding.btnBack.setOnClickListener { finish() }

        binding.btnPresetUniversal.setOnClickListener {
            cancelListening()
            gamepadManager.applyDefaultUniversalPreset()
            refreshBindingRows()
            Toast.makeText(this, "已应用通用手柄默认映射", Toast.LENGTH_SHORT).show()
        }

        binding.btnPresetSixBtn.setOnClickListener {
            cancelListening()
            gamepadManager.applySixButtonFighterPreset()
            refreshBindingRows()
            Toast.makeText(this, "已应用街霸 6 键布局预设", Toast.LENGTH_SHORT).show()
        }

        binding.cbAutoHideTouch.isChecked = gamepadManager.autoHideTouchWhenGamepad
        binding.cbAutoHideTouch.setOnCheckedChangeListener { _, checked ->
            gamepadManager.autoHideTouchWhenGamepad = checked
        }

        binding.cbLeftStick.isChecked = gamepadManager.leftStickAsDpad
        binding.cbLeftStick.setOnCheckedChangeListener { _, checked ->
            gamepadManager.leftStickAsDpad = checked
        }

        val dz = gamepadManager.deadzonePercent
        binding.sbDeadzone.progress = dz - 15
        binding.tvDeadzone.text = "摇杆死区：${dz}%"
        binding.sbDeadzone.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = progress + 15
                binding.tvDeadzone.text = "摇杆死区：${pct}%"
                gamepadManager.deadzonePercent = pct
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        buildBindingRows()
        refreshDetectedPads()
    }

    override fun onResume() {
        super.onResume()
        inputManager.registerInputDeviceListener(this, null)
        refreshDetectedPads()
    }

    override fun onPause() {
        super.onPause()
        inputManager.unregisterInputDeviceListener(this)
    }

    private fun buildBindingRows() {
        binding.llBindingsContainer.removeAllViews()
        valueViews.clear()
        val density = resources.displayMetrics.density

        for (action in ArcadeInput.ALL_ACTIONS) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_code_card)
                val padH = (16 * density).toInt()
                val padV = (14 * density).toInt()
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
                isClickable = true
                isFocusable = false
                setOnClickListener { startListeningFor(action) }
            }

            val tvLabel = TextView(this).apply {
                text = action.label
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvValue = TextView(this).apply {
                text = gamepadManager.getBinding(action.bit)?.displayName() ?: "未绑定"
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 14f
                setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
                setBackgroundColor(Color.parseColor("#0F172A"))
            }

            row.addView(tvLabel)
            row.addView(tvValue)
            binding.llBindingsContainer.addView(row)
            valueViews[action.bit] = tvValue
        }
    }

    private fun refreshBindingRows() {
        for (action in ArcadeInput.ALL_ACTIONS) {
            valueViews[action.bit]?.text = gamepadManager.getBinding(action.bit)?.displayName() ?: "未绑定"
        }
    }

    private fun startListeningFor(action: ArcadeInput.ActionMeta) {
        listeningAction = action
        binding.tvListeningBanner.visibility = View.VISIBLE
        binding.tvListeningBanner.text = "正在设置【${action.label}】：请按手柄任意按键、拨动摇杆或扳机（点此取消）"
        binding.tvListeningBanner.setOnClickListener { cancelListening() }
    }

    private fun cancelListening() {
        listeningAction = null
        binding.tvListeningBanner.visibility = View.GONE
    }

    private fun refreshDetectedPads() {
        val pads = GamepadManager.getConnectedGamepads()
        binding.tvDetectedPads.text = if (pads.isEmpty()) {
            "未检测到实体手柄（请通过蓝牙或 USB-OTG 连接手柄）"
        } else {
            "已连接手柄 (${pads.size})：${pads.joinToString(" / ")}"
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN) {
            if (listeningAction != null) {
                cancelListening()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        val target = listeningAction
        if (target != null && event.action == KeyEvent.ACTION_DOWN && GamepadManager.isGamepadOrKeyboardEvent(event)) {
            val newBind = InputBinding.Key(event.keyCode)
            gamepadManager.setBinding(target.bit, newBind)
            valueViews[target.bit]?.text = newBind.displayName()
            Toast.makeText(this, "${target.shortLabel} 已绑定为 ${newBind.displayName()}", Toast.LENGTH_SHORT).show()
            cancelListening()
            return true
        }

        // Live input tester when not binding
        if (gamepadManager.onKeyEvent(event)) {
            updateLiveTestText()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val target = listeningAction
        if (target != null) {
            val axisBind = gamepadManager.captureAxisBinding(event)
            if (axisBind != null) {
                gamepadManager.setBinding(target.bit, axisBind)
                valueViews[target.bit]?.text = axisBind.displayName()
                Toast.makeText(this, "${target.shortLabel} 已绑定为 ${axisBind.displayName()}", Toast.LENGTH_SHORT).show()
                cancelListening()
                return true
            }
        }

        if (gamepadManager.onGenericMotionEvent(event)) {
            updateLiveTestText()
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun updateLiveTestText() {
        val mask = gamepadManager.getCombinedMask()
        if (mask == 0) {
            binding.tvLiveTest.text = "实时测试：无按键按下"
            return
        }
        val active = ArcadeInput.ALL_ACTIONS
            .filter { (mask and it.bit) != 0 }
            .joinToString(" + ") { it.shortLabel }
        binding.tvLiveTest.text = "实时测试触发：$active"
    }

    override fun onInputDeviceAdded(deviceId: Int) = refreshDetectedPads()
    override fun onInputDeviceRemoved(deviceId: Int) = refreshDetectedPads()
    override fun onInputDeviceChanged(deviceId: Int) = refreshDetectedPads()
}
