package com.notestaking.app.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.lang.reflect.Proxy
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

class MsaaConfigChooserTest {
    private class StubConfig : EGLConfig()
    private class StubDisplay : EGLDisplay()

    @Test
    fun fallsBackToEs2BitWhenDriverRejectsEs3Bit() {
        val expected = StubConfig()
        val seenRenderableTypes = mutableListOf<Int>()

        val egl = Proxy.newProxyInstance(
            EGL10::class.java.classLoader,
            arrayOf(EGL10::class.java),
        ) { _, method, args ->
            if (method.name == "eglChooseConfig") {
                val spec = args[1] as IntArray
                val configs = args[2] as Array<EGLConfig?>?
                val numConfig = args[4] as IntArray
                val renderable = findAttr(spec, EGL10.EGL_RENDERABLE_TYPE)
                val samples = findAttr(spec, EGL10.EGL_SAMPLES) ?: 0
                if (configs == null && renderable != null) {
                    seenRenderableTypes += renderable
                }
                if (renderable == MsaaConfigChooser.EGL_OPENGL_ES2_BIT && samples == 0) {
                    numConfig[0] = 1
                    if (configs != null && configs.isNotEmpty()) configs[0] = expected
                    true
                } else {
                    numConfig[0] = 0
                    true
                }
            } else {
                false
            }
        } as EGL10

        val chooser = MsaaConfigChooser(preferredSamples = 4)
        val picked = chooser.chooseConfig(egl, StubDisplay())

        assertSame(expected, picked)
        assertEquals(0, chooser.chosenSamples)
        assertEquals(true, MsaaConfigChooser.EGL_OPENGL_ES3_BIT in seenRenderableTypes)
        assertEquals(true, MsaaConfigChooser.EGL_OPENGL_ES2_BIT in seenRenderableTypes)
    }

    private fun findAttr(spec: IntArray, key: Int): Int? {
        var i = 0
        while (i + 1 < spec.size && spec[i] != EGL10.EGL_NONE) {
            if (spec[i] == key) return spec[i + 1]
            i += 2
        }
        return null
    }
}
