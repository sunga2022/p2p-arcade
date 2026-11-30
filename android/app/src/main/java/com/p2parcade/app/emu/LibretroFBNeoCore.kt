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

        if (!LibretroBridge.nativeLoadCore(coreFile.absolutePath, romDir.absolutePath, saveDir.absolutePath)) {
            loadError = "加载 FBNeo 核心失败"
            return
        }

        if (!LibretroBridge.nativeLoadGame(romPath)) {
            LibretroBridge.nativeUnload()
            loadError = "无法加载 ROM（请确认是 FBNeo 兼容 ROM，NeoGeo 游戏需同时导入 neogeo.zip BIOS）"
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
        if (!isReady) return

        val vw = LibretroBridge.nativeGetVideoWidth()
        val vh = LibretroBridge.nativeGetVideoHeight()
        if (vw <= 0 || vh <= 0) return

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
