package com.p2parcade.app.emu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File

/**
 * Real FBNeo arcade emulator core backed by `libfbneo_libretro_android.so` via LibretroBridge.
 * Handles aspect-ratio video rendering, AudioTrack stereo PCM output, and GGPO state snapshots.
 */
class LibretroFBNeoCore(
    private val context: Context,
    private val romPath: String
) : EmulatorCore {

    private var pixelBuffer = IntArray(0)
    private var frameBitmap: Bitmap? = null
    private var bmpW = 0
    private var bmpH = 0

    private var audioTrack: AudioTrack? = null
    private val audioScratch = ShortArray(8192)
    private val paint = Paint().apply { isFilterBitmap = false }
    private val srcRect = Rect()
    private val dstRect = Rect()

    var isReady: Boolean = false
        private set
    var loadError: String? = null
        private set

    companion object {
        data class NeoGeoBiosMatch(
            val mode: String,
            val dipBios: String,
            val summary: String,
            val isValid: Boolean
        )

        fun detectNeoGeoBios(neogeoZip: File): NeoGeoBiosMatch {
            if (!neogeoZip.exists()) {
                return NeoGeoBiosMatch("MVS_EUR", "", "未找到 neogeo.zip", false)
            }
            return try {
                java.util.zip.ZipFile(neogeoZip).use { zf ->
                    val names = mutableSetOf<String>()
                    val crcs = mutableSetOf<Long>()
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (!e.isDirectory) {
                            names.add(e.name.substringAfterLast('/').lowercase())
                            crcs.add(e.crc and 0xFFFFFFFFL)
                        }
                    }

                    val hasSm1 = 0x94416d67L in crcs || "sm1.sm1" in names
                    val hasSfix = 0xc2ea0cfdL in crcs || "sfix.sfix" in names || "sfix.sfx" in names
                    val hasLo = 0x5a86cff2L in crcs || "000-lo.lo" in names

                    val (mode, dip, label) = when {
                        0x91b64be3L in crcs || "sp-s3.sp1" in names ->
                            Triple("MVS_EUR", "", "MVS ver.6 (sp-s3.sp1)")
                        names.any { it.startsWith("uni-bios") } ->
                            Triple("UNIBIOS", "", "UNIBIOS")
                        0x9036d879L in crcs || "sp-s2.sp1" in names ->
                            Triple("DIPSWITCH", "MVS Asia/Europe ver. 5 (1 slot)", "MVS ver.5 (sp-s2.sp1)")
                        0xe72943deL in crcs || "sp-u2.sp1" in names ->
                            Triple("MVS_USA", "", "MVS USA (sp-u2.sp1)")
                        0xf0e8f27dL in crcs || "vs-bios.rom" in names ->
                            Triple("MVS_JAP", "", "MVS JAP (vs-bios.rom)")
                        "asia-s3.rom" in names ->
                            Triple("AES_EUR", "", "AES EUR (asia-s3.rom)")
                        0xd27a71f1L in crcs || "neo-epo.sp1" in names ->
                            Triple("AES_JAP", "", "AES JAP (neo-epo.sp1)")
                        0x2723a5b5L in crcs || "sp-e.sp1" in names ->
                            Triple("DIPSWITCH", "MVS Asia/Europe ver. 3 (4 slot)", "MVS ver.3 (sp-e.sp1)")
                        else -> Triple("", "", "")
                    }

                    val missing = mutableListOf<String>()
                    if (mode.isEmpty()) missing.add("主板BIOS(sp-s2/sp-s3/unibios)")
                    if (!hasSm1) missing.add("sm1.sm1")
                    if (!hasSfix) missing.add("sfix.sfix/sfx")
                    if (!hasLo) missing.add("000-lo.lo")

                    if (missing.isEmpty()) {
                        NeoGeoBiosMatch(mode, dip, "已自动匹配 $label ✓", true)
                    } else {
                        NeoGeoBiosMatch(
                            if (mode.isNotEmpty()) mode else "MVS_EUR",
                            dip,
                            "缺少 ${missing.joinToString(", ")}（包内共 ${names.size} 个文件）",
                            false
                        )
                    }
                }
            } catch (_: Exception) {
                NeoGeoBiosMatch("MVS_EUR", "", "压缩包无法读取", false)
            }
        }
    }

    init {
        initialize()
    }

    private fun initialize() {
        if (!LibretroBridge.isNativeWrapperLoaded) {
            loadError = "未加载 NDK 胶水库 libp2parcade_libretro.so"
            return
        }

        val coreFile = File(context.applicationInfo.nativeLibraryDir, "libfbneo_libretro_android.so")
        if (!coreFile.exists()) {
            loadError = "未内置 libfbneo_libretro_android.so，请使用 GitHub Actions 构建的完整 APK"
            return
        }

        val romDir = File(context.filesDir, "roms").apply { mkdirs() }
        val saveDir = File(context.filesDir, "saves").apply { mkdirs() }
        val fbneoDir = File(romDir, "fbneo").apply { mkdirs() }

        // Ensure any previously imported uppercase BIOS files (e.g. NEOGEO.ZIP) are lowercase
        // and present in both roms/ and roms/fbneo/ for Linux case-sensitive lookup.
        romDir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".zip", ignoreCase = true) || f.name.endsWith(".7z", ignoreCase = true))) {
                val lowerName = f.name.lowercase()
                val target = if (f.name != lowerName) {
                    val renamed = File(romDir, lowerName)
                    if (f.renameTo(renamed)) renamed else f
                } else {
                    f
                }
                if (lowerName in setOf("neogeo.zip", "pgm.zip", "skns.zip", "qsound.zip", "decocass.zip", "isgsm.zip")) {
                    val mirror = File(fbneoDir, lowerName)
                    if (!mirror.exists() || mirror.length() != target.length()) {
                        try { target.copyTo(mirror, overwrite = true) } catch (_: Exception) {}
                    }
                }
            }
        }

        // Auto-configure FBNeo NeoGeo BIOS mode to match whatever BIOS ROMs exist in user's neogeo.zip
        val neogeoZip = File(romDir, "neogeo.zip")
        if (neogeoZip.exists()) {
            val match = detectNeoGeoBios(neogeoZip)
            LibretroBridge.nativeSetNeoGeoMode(match.mode, match.dipBios)
        }

        if (!LibretroBridge.nativeLoadCore(coreFile.absolutePath, romDir.absolutePath, saveDir.absolutePath)) {
            val detail = LibretroBridge.nativeGetLastError()
            loadError = "加载 FBNeo 核心失败：$detail"
            return
        }

        if (!LibretroBridge.nativeLoadGame(romPath)) {
            val detail = LibretroBridge.nativeGetLastError()
            LibretroBridge.nativeUnload()
            loadError = buildString {
                append("FBNeo 无法启动 ${File(romPath).name}\n")
                if (detail.isNotBlank()) append("核心提示：$detail\n")
                append("常见原因：\n1. NeoGeo 游戏需先导入 neogeo.zip BIOS\n2. 文件名需为标准英文简称（如 kof97.zip / sf2.zip），不能含中文或(1)\n3. 子版 ROM 需同时导入对应的主版父 ROM")
            }
            return
        }

        val sampleRate = LibretroBridge.nativeGetSampleRate().toInt().coerceIn(8000, 96000)
        setupAudioTrack(sampleRate)
        isReady = true
    }

    private fun setupAudioTrack(sampleRate: Int) {
        try {
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            audioTrack?.play()
        } catch (_: Exception) {
            audioTrack = null
        }
    }

    override fun reset() {
        if (isReady) LibretroBridge.nativeReset()
    }

    override fun stepFrame(p1Input: Int, p2Input: Int, suppressAudio: Boolean) {
        if (!isReady) return
        LibretroBridge.nativeRunFrame(p1Input, p2Input, suppressAudio)

        if (!suppressAudio) {
            val samples = LibretroBridge.nativeDrainAudio(audioScratch)
            if (samples > 0) {
                audioTrack?.write(audioScratch, 0, samples, AudioTrack.WRITE_NON_BLOCKING)
            }
        }
    }

    override fun render(canvas: Canvas, width: Int, height: Int) {
        canvas.drawColor(Color.BLACK)
        if (!isReady || width <= 0 || height <= 0) return

        val vw = LibretroBridge.nativeGetVideoWidth()
        val vh = LibretroBridge.nativeGetVideoHeight()
        if (vw <= 0 || vh <= 0) {
            val msgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 36f
                textAlign = Paint.Align.CENTER
            }
            val fc = LibretroBridge.nativeGetVideoFrameCount()
            val err = LibretroBridge.nativeGetLastError()
            canvas.drawText("FBNeo 运行中，等待画面帧 (frames=$fc)", width / 2f, height / 2f - 20f, msgPaint)
            if (err.isNotBlank()) {
                canvas.drawText(err, width / 2f, height / 2f + 30f, msgPaint)
            }
            return
        }

        val needed = vw * vh
        if (pixelBuffer.size < needed) {
            pixelBuffer = IntArray(needed)
        }
        val copied = LibretroBridge.nativeCopyVideoBuffer(pixelBuffer)
        if (copied < needed) return

        if (frameBitmap == null || bmpW != vw || bmpH != vh) {
            frameBitmap?.recycle()
            frameBitmap = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888)
            bmpW = vw
            bmpH = vh
        }

        val bmp = frameBitmap ?: return
        bmp.setPixels(pixelBuffer, 0, vw, 0, 0, vw, vh)

        // Preserve original arcade aspect ratio centered in landscape viewport
        val videoAspect = vw.toFloat() / vh.toFloat()
        val viewAspect = width.toFloat() / height.toFloat()
        val drawW: Int
        val drawH: Int
        if (viewAspect > videoAspect) {
            drawH = height
            drawW = (height * videoAspect).toInt()
        } else {
            drawW = width
            drawH = (width / videoAspect).toInt()
        }
        val left = (width - drawW) / 2
        val top = (height - drawH) / 2

        srcRect.set(0, 0, vw, vh)
        dstRect.set(left, top, left + drawW, top + drawH)
        canvas.drawBitmap(bmp, srcRect, dstRect, paint)
    }

    override fun saveState(): ByteArray {
        if (!isReady) return ByteArray(0)
        return LibretroBridge.nativeSaveState() ?: ByteArray(0)
    }

    override fun loadState(state: ByteArray) {
        if (!isReady || state.isEmpty()) return
        LibretroBridge.nativeLoadState(state)
    }

    override fun destroy() {
        isReady = false
        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null
        frameBitmap?.recycle()
        frameBitmap = null
        LibretroBridge.nativeUnload()
    }
}
