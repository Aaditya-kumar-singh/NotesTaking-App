package com.notestaking.app.gl

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrontBufferSupportTest {
    private val mutable = "EGL_KHR_mutable_render_buffer"
    private val refresh = "EGL_ANDROID_front_buffer_auto_refresh"

    @Test
    fun requiresBothExtensions() {
        assertFalse(supportsFrontBuffer(null))
        assertFalse(supportsFrontBuffer(""))
        assertFalse(supportsFrontBuffer(mutable))
        assertFalse(supportsFrontBuffer(refresh))
        assertTrue(supportsFrontBuffer("$mutable $refresh"))
        assertTrue(supportsFrontBuffer(" $refresh  EGL_KHR_partial_update $mutable "))
    }

    @Test
    fun rejectsPartialNames() {
        assertFalse(supportsFrontBuffer("${mutable}_extra $refresh"))
        assertFalse(supportsFrontBuffer("$mutable ${refresh}_extra"))
    }
}
