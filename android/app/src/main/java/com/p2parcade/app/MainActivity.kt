package com.p2parcade.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.p2parcade.app.databinding.ActivityMainBinding
import com.p2parcade.app.net.MatchInfo
import com.p2parcade.app.net.SignalingSession
import java.io.File

class MainActivity : AppCompatActivity(), SignalingSession.Listener {

    private lateinit var binding: ActivityMainBinding
    private var selectedRomPath: String? = null

    private val pickRomLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val saved = copyUriToRomsDir(uri)
            if (saved != null) {
                selectedRomPath = saved.absolutePath
                getSharedPreferences("p2p_arcade", MODE_PRIVATE)
                    .edit()
                    .putString("last_rom_path", saved.absolutePath)
                    .apply()
                updateRomLabel()
                Toast.makeText(this, "已导入 ROM: ${saved.name}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val pickBiosLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val saved = copyUriToRomsDir(uri)
            if (saved != null) {
                Toast.makeText(this, "已导入 BIOS: ${saved.name}（与 ROM 同目录）", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val savedRom = getSharedPreferences("p2p_arcade", MODE_PRIVATE).getString("last_rom_path", null)
        if (!savedRom.isNullOrBlank() && File(savedRom).exists()) {
            selectedRomPath = savedRom
        }
        updateRomLabel()

        binding.btnPickRom.setOnClickListener {
            pickRomLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        }

        binding.btnPickBios.setOnClickListener {
            pickBiosLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        }

        binding.btnCopyCode.setOnClickListener {
            val code = SignalingSession.myCode
            if (code.isBlank()) {
                Toast.makeText(this, "尚未获取连接码，请先连接服务器", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("ArcadeCode", code))
            Toast.makeText(this, "已复制连接码: $code", Toast.LENGTH_SHORT).show()
        }

        binding.btnConnectFriend.setOnClickListener {
            val friendCode = binding.etFriendCode.text.toString().trim()
            if (friendCode.length < 6) {
                Toast.makeText(this, "请输入 6 位好友连接码", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.tvLog.text = "正在请求连线好友 $friendCode ..."
            SignalingSession.connectToFriend(friendCode)
        }

        binding.btnReconnect.setOnClickListener {
            connectToServer()
        }

        binding.btnLocalTest.setOnClickListener {
            launchGame(localOnly = true)
        }

        binding.btnKeyConfig.setOnClickListener {
            startActivity(Intent(this, KeyConfigActivity::class.java))
        }

        connectToServer()
    }

    override fun onResume() {
        super.onResume()
        SignalingSession.listener = this
        if (SignalingSession.myCode.isNotBlank()) {
            binding.tvMyCode.text = SignalingSession.myCode
        }
    }

    private fun updateRomLabel() {
        val path = selectedRomPath
        if (path != null && File(path).exists()) {
            binding.tvSelectedRom.text = "已选: ${File(path).name}"
        } else {
            binding.tvSelectedRom.text = "未选择 ROM（将使用内置 60fps 测试画布）"
        }
    }

    private fun copyUriToRomsDir(uri: Uri): File? {
        return try {
            val fileName = queryDisplayName(uri) ?: "arcade_rom.zip"
            val romsDir = File(filesDir, "roms").apply { mkdirs() }
            val outFile = File(romsDir, fileName)
            contentResolver.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            outFile
        } catch (e: Exception) {
            Toast.makeText(this, "导入失败: ${e.message}", Toast.LENGTH_LONG).show()
            null
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun launchGame(localOnly: Boolean) {
        val intent = Intent(this, GameActivity::class.java)
        intent.putExtra(GameActivity.EXTRA_LOCAL_ONLY, localOnly)
        intent.putExtra(GameActivity.EXTRA_ROM_PATH, selectedRomPath)
        startActivity(intent)
    }

    private fun connectToServer() {
        val raw = binding.etServerAddr.text.toString().trim()
        val parts = raw.split(":")
        val host = parts.getOrNull(0)?.trim().orEmpty()
        val port = parts.getOrNull(1)?.toIntOrNull() ?: 7788
        if (host.isBlank()) {
            Toast.makeText(this, "请填写有效的服务器地址", Toast.LENGTH_SHORT).show()
            return
        }
        binding.tvStatus.text = "正在连接 $host:$port ..."
        binding.tvMyCode.text = "--- ---"
        SignalingSession.listener = this
        SignalingSession.connect(host, port)
    }

    override fun onWelcome(code: String, publicUdpHint: String) {
        runOnUiThread {
            binding.tvMyCode.text = code
            binding.tvStatus.text = "在线 | 等待好友连线 ($publicUdpHint)"
            binding.tvLog.text = "已分配连接码 $code，告知好友即可连过来，或输入好友码连过去。"
        }
    }

    override fun onMatchReady(match: MatchInfo) {
        runOnUiThread {
            binding.tvLog.text = "配对成功！对手 ${match.peerCode}，正在进入对战..."
            launchGame(localOnly = false)
        }
    }

    override fun onError(message: String) {
        runOnUiThread {
            binding.tvLog.text = "提示: $message"
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDisconnected(reason: String) {
        runOnUiThread {
            binding.tvStatus.text = reason
            binding.tvMyCode.text = "--- ---"
        }
    }
}
