package com.blocklauncher.app

import android.app.Activity
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * On-screen Android OpenGL ES smoke test.
 *
 * This proves that the app can create a window-backed EGL surface and render
 * through the device GPU. It is deliberately not advertised as an LWJGL/GLFW
 * implementation or as a Minecraft-ready backend.
 */
class AndroidGraphicsTestActivity : Activity() {
    private lateinit var glView: GLSurfaceView
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(17, 26, 22))
            setPadding(20, 24, 20, 16)
        }
        val title = TextView(this).apply {
            text = "Тест графического окна Android"
            textSize = 21f
            setTextColor(Color.WHITE)
        }
        status = TextView(this).apply {
            text = "Создаём EGL-окно и OpenGL ES renderer…"
            textSize = 13f
            setTextColor(Color.rgb(183, 201, 186))
            setPadding(0, 10, 0, 14)
        }
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setRenderer(TriangleRenderer { message ->
                runOnUiThread { status.text = message }
            })
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            preserveEGLContextOnPause = false
        }
        val note = TextView(this).apply {
            text = "Если виден зелёный треугольник на тёмном фоне, приложение действительно рисует в экранное OpenGL ES окно. Это базовый Android renderer, не сам LWJGL/GLFW и пока не запуск Minecraft."
            textSize = 12f
            setTextColor(Color.rgb(183, 201, 186))
            setPadding(0, 14, 0, 0)
        }

        root.addView(title)
        root.addView(status)
        root.addView(glView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        root.addView(note)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (::glView.isInitialized) glView.onResume()
    }

    override fun onPause() {
        if (::glView.isInitialized) glView.onPause()
        super.onPause()
    }

    private class TriangleRenderer(
        private val report: (String) -> Unit
    ) : GLSurfaceView.Renderer {
        private var program = 0
        private var positionAttribute = -1
        private var colorUniform = -1
        private val vertices: FloatBuffer = ByteBuffer
            .allocateDirect(9 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(floatArrayOf(
                0.0f, 0.72f, 0.0f,
                -0.68f, -0.55f, 0.0f,
                0.68f, -0.55f, 0.0f
            ))
            .apply { position(0) }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0.035f, 0.11f, 0.07f, 1f)
            val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, """
                attribute vec4 aPosition;
                void main() { gl_Position = aPosition; }
            """.trimIndent())
            val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, """
                precision mediump float;
                uniform vec4 uColor;
                void main() { gl_FragColor = uColor; }
            """.trimIndent())
            if (vertexShader == 0 || fragmentShader == 0) {
                report("ОШИБКА: не удалось скомпилировать OpenGL ES shaders.")
                return
            }
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vertexShader)
            GLES20.glAttachShader(program, fragmentShader)
            GLES20.glLinkProgram(program)
            val linked = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
            GLES20.glDeleteShader(vertexShader)
            GLES20.glDeleteShader(fragmentShader)
            if (linked[0] == 0) {
                val reason = GLES20.glGetProgramInfoLog(program)
                GLES20.glDeleteProgram(program)
                program = 0
                report("ОШИБКА линковки OpenGL ES: $reason")
                return
            }
            positionAttribute = GLES20.glGetAttribLocation(program, "aPosition")
            colorUniform = GLES20.glGetUniformLocation(program, "uColor")
            val version = GLES20.glGetString(GLES20.GL_VERSION) ?: "неизвестна"
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER) ?: "неизвестен"
            report("УСПЕХ: экранный EGL surface создан; OpenGL ES renderer готов. $version • $renderer")
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            if (program == 0 || positionAttribute < 0 || colorUniform < 0) return
            GLES20.glUseProgram(program)
            GLES20.glUniform4f(colorUniform, 0.28f, 0.92f, 0.48f, 1f)
            vertices.position(0)
            GLES20.glEnableVertexAttribArray(positionAttribute)
            GLES20.glVertexAttribPointer(positionAttribute, 3, GLES20.GL_FLOAT, false, 0, vertices)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
            GLES20.glDisableVertexAttribArray(positionAttribute)
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            if (shader == 0) return 0
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val compiled = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
            if (compiled[0] == 0) {
                GLES20.glDeleteShader(shader)
                return 0
            }
            return shader
        }
    }
}
