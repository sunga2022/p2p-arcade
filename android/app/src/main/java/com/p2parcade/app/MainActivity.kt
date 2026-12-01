package com.p2parcade.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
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

    private val requestReadStorageLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            scanPhoneForRoms()
        } else {
            Toast.makeText(this, "需要存储读取权限才能扫描 QQ/微信目录", Toast.LENGTH_LONG).show()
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
            pickRomLauncher.launch(arrayOf("*/*"))
        }

        binding.btnPickBios.setOnClickListener {
            pickBiosLauncher.launch(arrayOf("*/*"))
        }

        binding.btnScanRoms.setOnClickListener {
            ensureStoragePermissionAndScan()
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
        val files = romsDir.listFiles { f ->
            f.isFile && (f.name.endsWith(".zip", ignoreCase = true) || f.name.endsWith(".7z", ignoreCase = true))
        }
            ?.sortedBy { it.name.lowercase() }
            .orEmpty()
        if (files.isEmpty()) {
            Toast.makeText(this, "还没有已导入的 ROM，可从 QQ 点“用其他应用打开”直接导入", Toast.LENGTH_LONG).show()
            return
        }
        val names = files.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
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

    private fun ensureStoragePermissionAndScan() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                Toast.makeText(
                    this,
                    "请开启「所有文件访问权限」，返回后再点一次扫描即可找到 QQ/微信里的 zip",
                    Toast.LENGTH_LONG
                ).show()
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
                return
            }
            scanPhoneForRoms()
        } else {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                scanPhoneForRoms()
            } else {
                requestReadStorageLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
    }

    private fun scanPhoneForRoms() {
        val ext = Environment.getExternalStorageDirectory()
        val candidateDirs = listOf(
            File(ext, "Download/QQ"),
            File(ext, "Download/WeiXin"),
            File(ext, "Download"),
            File(ext, "Tencent/QQfile_recv"),
            File(ext, "Android/data/com.tencent.mobileqq/Tencent/QQfile_recv"),
            File(ext, "Android/data/com.tencent.mm/MicroMsg/Download"),
            File(ext, "Documents"),
            File(ext, "ROMs"),
            File(ext, "roms")
        )

        val found = LinkedHashMap<String, File>()
        fun walk(dir: File, depth: Int) {
            if (depth > 3 || !dir.exists() || !dir.isDirectory) return
            val children = dir.listFiles() ?: return
            for (f in children) {
                if (f.isFile) {
                    val low = f.name.lowercase()
                    if (low.endsWith(".zip") || low.endsWith(".7z")) {
                        found[f.absolutePath] = f
                    }
                } else if (f.isDirectory && !f.name.startsWith(".")) {
                    walk(f, depth + 1)
                }
            }
        }

        for (d in candidateDirs) {
            walk(d, 0)
        }

        val sorted = found.values.sortedByDescending { it.lastModified() }
        if (sorted.isEmpty()) {
            Toast.makeText(
                this,
                "未在 QQ/微信/Download 目录找到 .zip 文件，请先在 QQ 里点击该文件完成下载",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val labels = sorted.map { f ->
            val sizeMb = String.format("%.1f MB", f.length() / (1024.0 * 1024.0))
            val relParent = f.parentFile?.absolutePath?.removePrefix(ext.absolutePath).orEmpty()
            "${f.name} ($sizeMb)\n$relParent"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("扫描到 ${sorted.size} 个压缩包（最新在最前）")
            .setItems(labels) { _, which ->
                importLocalFile(sorted[which])
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun importLocalFile(src: File) {
        try {
            val romsDir = File(filesDir, "roms").apply { mkdirs() }
            val dst = File(romsDir, src.name)
            src.copyTo(dst, overwrite = true)

            val lower = dst.name.lowercase()
            val isBios = lower in setOf("neogeo.zip", "pgm.zip", "skns.zip", "qsound.zip", "decocass.zip", "isgsm.zip")
            if (isBios) {
                Toast.makeText(this, "已导入 BIOS: ${dst.name}", Toast.LENGTH_LONG).show()
            } else {
                selectedRomPath = dst.absolutePath
                getSharedPreferences("p2p_arcade", MODE_PRIVATE)
                    .edit()
                    .putString("last_rom_path", dst.absolutePath)
                    .apply()
                updateRomLabel()
                Toast.makeText(this, "已导入并选中 ROM: ${dst.name}", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "导入失败: ${e.message}", Toast.LENGTH_LONG).show()
        }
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
