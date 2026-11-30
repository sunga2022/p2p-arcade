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
        handleIncomingIntent(intent)

        binding.tvSelectedRom.setOnClickListener {
            showImportedRomsDialog()
        }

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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        val uri: Uri? = when (incoming.action) {
            Intent.ACTION_VIEW -> incoming.data
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                incoming.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            else -> null
        }
        if (uri == null) return

        val saved = copyUriToRomsDir(uri) ?: return
        val lower = saved.name.lowercase()
        val isBios = lower in setOf("neogeo.zip", "pgm.zip", "skns.zip", "qsound.zip", "decocass.zip", "isgsm.zip")
        if (isBios) {
            Toast.makeText(this, "已从外部导入 BIOS: ${saved.name}", Toast.LENGTH_LONG).show()
        } else {
            selectedRomPath = saved.absolutePath
            getSharedPreferences("p2p_arcade", MODE_PRIVATE)
                .edit()
                .putString("last_rom_path", saved.absolutePath)
                .apply()
            updateRomLabel()
            Toast.makeText(this, "已直接导入并选中 ROM: ${saved.name}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showImportedRomsDialog() {
        val romsDir = File(filesDir, "roms")
        val files = romsDir.listFiles { f -> f.isFile && f.name.endsWith(".zip", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase() }
            .orEmpty()
        if (files.isEmpty()) {
            Toast.makeText(this, "还没有已导入的 ROM，可从 QQ 点“用其他应用打开”直接导入", Toast.LENGTH_LONG).show()
            return
        }
        val names = files.map { it.name }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("切换已导入的 ROM (${files.size})")
            .setItems(names) { _, which ->
                val chosen = files[which]
                selectedRomPath = chosen.absolutePath
                getSharedPreferences("p2p_arcade", MODE_PRIVATE)
                    .edit()
                    .putString("last_rom_path", chosen.absolutePath)
                    .apply()
                updateRomLabel()
                Toast.makeText(this, "已切换 ROM: ${chosen.name}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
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
            binding.tvSelectedRom.text = "已选: ${File(path).name}（点此切换已导入列表）"
        } else {
            binding.tvSelectedRom.text = "未选择 ROM（可从 QQ 直接用本应用打开 .zip 导入）"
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

    companion object {
        private const val BUILTIN_SERVER_HOST = "www.sgyaogan.com"
        private const val BUILTIN_FALLBACK_IP = "47.121.180.206"
        private const val BUILTIN_SERVER_PORT = 7788
    }

    private fun connectToServer() {
        binding.tvStatus.text = "正在自动连接匹配服务器..."
        binding.tvMyCode.text = "--- ---"
        SignalingSession.listener = this
        SignalingSession.connect(BUILTIN_SERVER_HOST, BUILTIN_SERVER_PORT, fallbackHost = BUILTIN_FALLBACK_IP)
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
