package com.blocklauncher.app

import android.view.Surface

/**
 * Minimal native Android EGL window bridge.
 *
 * This is the platform window/context foundation for the future GLFW adapter.
 * It does not implement LWJGL, GL4ES, or Minecraft rendering yet.
 */
object NativeEglBridge {
    init {
        System.loadLibrary("blocklauncher")
    }

    fun create(surface: Surface): String = nativeCreate(surface)
    fun clearAndSwap(): String = nativeClearAndSwap()
    fun destroy() = nativeDestroy()

    private external fun nativeCreate(surface: Surface): String
    private external fun nativeClearAndSwap(): String
    private external fun nativeDestroy()
}
