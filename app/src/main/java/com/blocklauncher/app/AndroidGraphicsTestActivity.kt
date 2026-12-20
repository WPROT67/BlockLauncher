package com.blocklauncher.app

import android.app.Activity
import android.graphics.Color
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * On-screen OpenGL ES 3.0 Android window smoke test.
 *
 * This verifies a window-backed ES 3 context and shader pipeline. It is not
 * an LWJGL/GLFW implementation and does not claim Minecraft is launch-ready.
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
            text = "Тест графического окна Android (OpenGL ES 3)"
            textSize = 21f
            setTextColor(Color.WHITE)
        }
        status = TextView(this).apply {
            text = "Создаём EGL-окно и OpenGL ES 3 renderer…"
            textSize = 13f
            setTextColor(Color.rgb(183, 201, 186))
            setPadding(0, 10, 0, 14)
        }
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(TriangleRenderer { message ->
                runOnUiThread { status.text = message }
            })
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            preserveEGLContextOnPause = false
        }
        val note = TextView(this).apply {
            text = "Если виден зелёный треугольник, приложение создало экранный OpenGL ES 3 context и выполнило GLSL ES 3 shaders. Это проверка Android renderer, не сам LWJGL/GLFW и пока не запуск Minecraft."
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
            GLES30.glClearColor(0.035f, 0.11f, 0.07f, 1f)
            val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, """
                #version 300 es
                in vec3 aPosition;
                void main() { gl_Position = vec4(aPosition, 1.0); }
            """.trimIndent())
            val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, """
                #version 300 es
                precision mediump float;
                uniform vec4 uColor;
                out vec4 fragColor;
                void main() { fragColor = uColor; }
            """.trimIndent())
            if (vertexShader == 0 || fragmentShader == 0) {
                report("ОШИБКА: не удалось скомпилировать GLSL ES 3 shaders.")
                return
            }
            program = GLES30.glCreateProgram()
            GLES30.glAttachShader(program, vertexShader)
            GLES30.glAttachShader(program, fragmentShader)
            GLES30.glLinkProgram(program)
            val linked = IntArray(1)
            GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0)
            GLES30.glDeleteShader(vertexShader)
            GLES30.glDeleteShader(fragmentShader)
            if (linked[0] == 0) {
                val reason = GLES30.glGetProgramInfoLog(program)
                GLES30.glDeleteProgram(program)
                program = 0
                report("ОШИБКА линковки GLSL ES 3: $reason")
                return
            }
            positionAttribute = GLES30.glGetAttribLocation(program, "aPosition")
            colorUniform = GLES30.glGetUniformLocation(program, "uColor")
            val version = GLES30.glGetString(GLES30.GL_VERSION) ?: "неизвестна"
            val renderer = GLES30.glGetString(GLES30.GL_RENDERER) ?: "неизвестен"
            val shading = GLES30.glGetString(GLES30.GL_SHADING_LANGUAGE_VERSION) ?: "неизвестна"
            report("УСПЕХ: экранный EGL surface и OpenGL ES 3 context готовы. $version • GLSL $shading • $renderer")
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES30.glViewport(0, 0, width, height)
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            if (program == 0 || positionAttribute < 0 || colorUniform < 0) return
            GLES30.glUseProgram(program)
            GLES30.glUniform4f(colorUniform, 0.28f, 0.92f, 0.48f, 1f)
            vertices.position(0)
            GLES30.glEnableVertexAttribArray(positionAttribute)
            GLES30.glVertexAttribPointer(positionAttribute, 3, GLES30.GL_FLOAT, false, 0, vertices)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            GLES30.glDisableVertexAttribArray(positionAttribute)
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            if (shader == 0) return 0
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val compiled = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
            if (compiled[0] == 0) {
                val reason = GLES30.glGetShaderInfoLog(shader)
                GLES30.glDeleteShader(shader)
                report("ОШИБКА компиляции GLSL ES 3: $reason")
                return 0
            }
            return shader
        }
    }
}
