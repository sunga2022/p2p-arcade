package com.p2parcade.app.emu

/**
 * JNI bridge to `libp2parcade_libretro.so` (compiled from `libretro_jni.cpp`),
 * which dynamically loads `libfbneo_libretro_android.so` via dlopen.
 */
object LibretroBridge {
    @Volatile
    var isNativeWrapperLoaded: Boolean = false
        private set

    init {
        isNativeWrapperLoaded = try {
            System.loadLibrary("p2parcade_libretro")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    external fun nativeSetNeoGeoMode(mode: String, dipBios: String)
    external fun nativeLoadCore(corePath: String, systemDir: String, saveDir: String): Boolean
    external fun nativeLoadGame(romPath: String): Boolean
    external fun nativeRunFrame(p1Mask: Int, p2Mask: Int, suppressAudio: Boolean)
    external fun nativeGetVideoWidth(): Int
    external fun nativeGetVideoHeight(): Int
    external fun nativeGetVideoFrameCount(): Long
    external fun nativeGetSampleRate(): Double
    external fun nativeGetLastError(): String
    external fun nativeCopyVideoBuffer(dstArray: IntArray): Int
    external fun nativeDrainAudio(dstArray: ShortArray): Int
    external fun nativeSaveState(): ByteArray?
    external fun nativeLoadState(state: ByteArray): Boolean
    external fun nativeReset()
    external fun nativeUnload()
}
