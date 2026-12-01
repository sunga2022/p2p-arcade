package com.p2parcade.app

import android.annotation.SuppressLint
import android.content.Intent
import android.hardware.input.InputManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.p2parcade.app.databinding.ActivityGameBinding
import com.p2parcade.app.emu.ArcadeInput
import com.p2parcade.app.emu.EmulatorCore
import com.p2parcade.app.emu.LibretroFBNeoCore
import com.p2parcade.app.emu.PrototypeArenaCore
import com.p2parcade.app.input.GamepadManager
import com.p2parcade.app.net.P2PNetplayEngine
import com.p2parcade.app.net.RollbackManager
import com.p2parcade.app.net.SignalingSession
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class GameActivity : AppCompatActivity(), InputManager.InputDeviceListener {

    companion object {
        const val EXTRA_LOCAL_ONLY = "local_only"
        const val EXTRA_ROM_PATH = "rom_path"
    }

    private lateinit var binding: ActivityGameBinding
    private lateinit var core: EmulatorCore
    private lateinit var gamepadManager: GamepadManager
    private lateinit var inputManager: InputManager

    private var netplay: P2PNetplayEngine? = null
    private var rollback: RollbackManager? = null
    private var localOnly = false
    private var localRole = 1 // 1=P1, 2=P2

    private val touchInputMask = AtomicInteger(0)
    private val running = AtomicBoolean(false)
    private var receivedHardwarePadInput = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGameBinding.inflate(layoutInflater)
        setContentView(binding.root)

        gamepadManager = GamepadManager(this)
        inputManager = getSystemService(INPUT_SERVICE) as InputManager

        localOnly = intent.getBooleanExtra(EXTRA_LOCAL_ONLY, false)
        val romPath = intent.getStringExtra(EXTRA_ROM_PATH)

        core = createCore(romPath)

        val match = SignalingSession.activeMatch
        val udpSock = SignalingSession.udpSocket

        if (!localOnly && match != null && udpSock != null) {
            localRole = match.role
            binding.tvHudRole.text = if (localRole == 1) "P1 房主" else "P2 客机 (${match.peerCode})"
            val engine = P2PNetplayEngine(match, udpSock).also { it.start() }
            netplay = engine
            rollback = RollbackManager(core, engine, localRole)
        } else {
            localOnly = true
            localRole = 1
            val romLabel = if (!romPath.isNullOrBlank()) File(romPath).name else "内置画布"
            binding.tvHudRole.text = "P1 单机 ($romLabel)"
            binding.tvHudNet.text = "单机打电脑 | 60 FPS"
        }

        setupTouchControls()
        binding.btnToggleTouch.setOnClickListener {
            val currentlyHidden = binding.touchControlsContainer.visibility != View.VISIBLE
            if (currentlyHidden) {
                // User explicitly wants to show touch controls
                receivedHardwarePadInput = false
                gamepadManager.forceHideTouchControls = false
                setTouchOverlayVisible(true)
            } else {
                // User explicitly wants to hide touch controls
                gamepadManager.forceHideTouchControls = true
                setTouchOverlayVisible(false)
            }
        }
        binding.btnHudKeyConfig.setOnClickListener {
            startActivity(Intent(this, KeyConfigActivity::class.java))
        }
        binding.btnExitGame.setOnClickListener { finish() }

        updateTouchVisibility()
        startGameLoop()
    }

    override fun onResume() {
        super.onResume()
        gamepadManager.loadBindings()
        gamepadManager.clearLiveState()
        inputManager.registerInputDeviceListener(this, null)
        updateTouchVisibility()
    }

    override fun onPause() {
        super.onPause()
        inputManager.unregisterInputDeviceListener(this)
    }

    private fun setTouchOverlayVisible(visible: Boolean) {
        binding.touchControlsContainer.visibility = if (visible) View.VISIBLE else View.GONE
        binding.btnToggleTouch.text = if (visible) "隐藏按键" else "显示按键"
        if (!visible) {
            touchInputMask.set(0)
        }
    }

    private fun updateTouchVisibility() {
        val hasPad = receivedHardwarePadInput || GamepadManager.getConnectedGamepads().isNotEmpty()
        val hideTouch = gamepadManager.forceHideTouchControls || (hasPad && gamepadManager.autoHideTouchWhenGamepad)
        setTouchOverlayVisible(!hideTouch)
    }

    private fun createCore(romPath: String?): EmulatorCore {
        if (!romPath.isNullOrBlank() && File(romPath).exists()) {
            val fbneo = LibretroFBNeoCore(this, romPath)
            if (fbneo.isReady) {
                return fbneo
            }
            val errMsg = fbneo.loadError ?: "FBNeo 加载失败"
            fbneo.destroy()
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("ROM 加载失败")
                .setMessage(errMsg)
                .setPositiveButton("知道了", null)
                .show()
        }
        return PrototypeArenaCore().also { it.reset() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindTouchButton(view: View, bit: Int) {
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> setTouchBit(bit, true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> setTouchBit(bit, false)
            }
            true
        }
    }

    private fun setupTouchControls() {
        bindTouchButton(binding.btnUp, ArcadeInput.UP)
        bindTouchButton(binding.btnDown, ArcadeInput.DOWN)
        bindTouchButton(binding.btnLeft, ArcadeInput.LEFT)
        bindTouchButton(binding.btnRight, ArcadeInput.RIGHT)
        bindTouchButton(binding.btnA, ArcadeInput.BTN_A)
        bindTouchButton(binding.btnB, ArcadeInput.BTN_B)
        bindTouchButton(binding.btnC, ArcadeInput.BTN_C)
        bindTouchButton(binding.btnD, ArcadeInput.BTN_D)
        bindTouchButton(binding.btnE, ArcadeInput.BTN_E)
        bindTouchButton(binding.btnF, ArcadeInput.BTN_F)
        bindTouchButton(binding.btnCoin, ArcadeInput.COIN)
        bindTouchButton(binding.btnStart, ArcadeInput.START)
    }

    private fun setTouchBit(bit: Int, pressed: Boolean) {
        while (true) {
            val cur = touchInputMask.get()
            val next = if (pressed) cur or bit else cur and bit.inv()
            if (touchInputMask.compareAndSet(cur, next)) break
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (gamepadManager.onKeyEvent(event)) {
            if (!receivedHardwarePadInput && gamepadManager.autoHideTouchWhenGamepad) {
                receivedHardwarePadInput = true
                setTouchOverlayVisible(false)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (gamepadManager.onGenericMotionEvent(event)) {
            if (!receivedHardwarePadInput && gamepadManager.autoHideTouchWhenGamepad) {
                receivedHardwarePadInput = true
                setTouchOverlayVisible(false)
            }
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onInputDeviceAdded(deviceId: Int) = runOnUiThread { updateTouchVisibility() }
    override fun onInputDeviceRemoved(deviceId: Int) = runOnUiThread { updateTouchVisibility() }
    override fun onInputDeviceChanged(deviceId: Int) = runOnUiThread { updateTouchVisibility() }

    private fun startGameLoop() {
        running.set(true)
        Thread {
            var lastHudUpdate = 0L
            val frameDurationNs = 1_000_000_000L / 60L

            while (running.get()) {
                val startNs = System.nanoTime()
                try {
                    val myInput = touchInputMask.get() or gamepadManager.getCombinedMask()

                    val rb = rollback
                    val engine = netplay

                    if (localOnly || rb == null || engine == null) {
                        core.stepFrame(myInput, 0, suppressAudio = false)
                    } else {
                        rb.tick(myInput)
                    }

                    binding.arcadeCanvas.drawFrame(core)

                    val nowMs = System.currentTimeMillis()
                    if (!localOnly && engine != null && rb != null && nowMs - lastHudUpdate > 500L) {
                        lastHudUpdate = nowMs
                        val modeText = when (engine.mode) {
                            P2PNetplayEngine.TransportMode.PUNCHING -> "纯 P2P 打洞中..."
                            P2PNetplayEngine.TransportMode.DIRECT_P2P -> "纯 P2P 直连"
                        }
                        val rtt = engine.rttMs.get()
                        val rttStr = if (rtt >= 0) "${rtt}ms" else "--"
                        val rbCount = rb.rollbackCount
                        val f = rb.currentFrame
                        runOnUiThread {
                            binding.tvHudNet.text = "$modeText | RTT: $rttStr | 回滚: $rbCount | F$f"
                        }
                    }
                } catch (t: Throwable) {
                    runOnUiThread {
                        binding.tvHudNet.text = "运行异常: ${t.message}"
                    }
                }

                val elapsedNs = System.nanoTime() - startNs
                val sleepNs = frameDurationNs - elapsedNs
                if (sleepNs > 0) {
                    try {
                        Thread.sleep(sleepNs / 1_000_000L, (sleepNs % 1_000_000L).toInt())
                    } catch (_: InterruptedException) {
                    }
                }
            }
        }.start()
    }

    override fun onDestroy() {
        running.set(false)
        netplay?.stop()
        if (!localOnly) {
            SignalingSession.leaveMatch()
        }
        core.destroy()
        super.onDestroy()
    }
}
