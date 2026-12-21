package com.blocklauncher.app

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Smoke test for the native EGL/ANativeWindow bridge.
 * It only clears and presents a frame; it is not the Minecraft renderer.
 */
class NativeEglTestActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var status: TextView
    private var ready = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(17, 26, 22))
            setPadding(20, 24, 20, 16)
        }
        status = TextView(this).apply {
            text = "Ожидание Android Surface…"
            textSize = 15f
            setTextColor(Color.WHITE)
        }
        val surface = SurfaceView(this)
        surface.holder.addCallback(this)
        root.addView(status)
        root.addView(surface, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val result = runCatching { NativeEglBridge.create(holder.surface) }
            .getOrElse { "Ошибка native EGL: ${it.message ?: it.javaClass.simpleName}" }
        ready = result.startsWith("Native EGL window ready")
        status.text = result
        if (ready) status.text = result + "\n" + NativeEglBridge.clearAndSwap()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (ready) status.text = NativeEglBridge.clearAndSwap()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        ready = false
        NativeEglBridge.destroy()
        status.text = "Native EGL surface released."
    }

    override fun onDestroy() {
        if (ready) NativeEglBridge.destroy()
        ready = false
        super.onDestroy()
    }
}
