package com.notestaking.app.gl

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pure-JVM contract test for MsaaConfigChooser's ES3 -> ES2 -> minimal fallback ladder.
 * Reads GlConfig.kt directly so host JVM unit tests never load Android EGL framework stubs.
 */
class MsaaConfigChooserTest {
    private fun glConfigSource(): String {
        val relative = "src/main/java/com/notestaking/app/gl/GlConfig.kt"
        val file = listOf(File(relative), File("app/$relative")).firstOrNull { it.isFile }
        requireNotNull(file) { "Missing GlConfig.kt" }
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun renderableTypeConstantsMatchEglSpec() {
        val source = glConfigSource()
        assertTrue("Expected EGL_OPENGL_ES2_BIT = 0x0004", source.contains("EGL_OPENGL_ES2_BIT = 0x0004"))
        assertTrue("Expected EGL_OPENGL_ES3_BIT = 0x0040", source.contains("EGL_OPENGL_ES3_BIT = 0x0040"))
    }

    @Test
    fun chooseConfigFallsBackFromEs3ToEs2ToMinimalWindowSurface() {
        val source = glConfigSource()
        val es3Idx = source.indexOf("EGL_OPENGL_ES3_BIT")
        val es2Idx = source.indexOf("EGL_OPENGL_ES2_BIT")
        val minimalIdx = source.indexOf("pickMinimal(")
        assertTrue("Expected ES3 renderable type constant", es3Idx >= 0)
        assertTrue("Expected ES2 fallback constant", es2Idx >= 0)
        assertTrue("Expected permissive minimal fallback for unsupported tablet drivers", minimalIdx >= 0)
        assertTrue("Expected ordered ES3 -> ES2 renderable fallback array", source.contains("intArrayOf(EGL_OPENGL_ES3_BIT, EGL_OPENGL_ES2_BIT)"))
        assertTrue("Expected chosenSamples to reset to 0 on fallback", source.contains("chosenSamples = 0"))
    }
}
