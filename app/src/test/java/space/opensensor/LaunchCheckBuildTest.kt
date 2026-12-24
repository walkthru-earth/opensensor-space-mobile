package space.opensensor

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import space.opensensor.app.BuildConfig
import space.opensensor.model.LaunchCheck

/** A missed launch may fail a debug build only, never one on a user's phone. */
class LaunchCheckBuildTest {
    private val before = LaunchCheck.strict

    @After
    fun restore() {
        LaunchCheck.strict = before
    }

    /**
     * Loads the application class again beside a [BuildConfig] of [debug], as the release build has it.
     * The debug one reads its flag from the text "true", so the copy only holds another text.
     */
    private fun startApplication(debug: Boolean) {
        val own = setOf(OpenSensorApplication::class.java.name, OpenSensorApplication::class.java.superclass.name, BuildConfig::class.java.name)
        val loader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name.substringBefore('$') !in own) return super.loadClass(name, resolve)
                findLoadedClass(name)?.let { return it }
                var bytes = checkNotNull(parent.getResourceAsStream(name.replace('.', '/') + ".class")).use { it.readBytes() }
                if (name == BuildConfig::class.java.name) bytes = bytes.withText("true", debug.toString())
                return defineClass(name, bytes, 0, bytes.size)
            }
        }
        val config = loader.loadClass(BuildConfig::class.java.name)
        assertTrue("the copy is a build with DEBUG $debug", config.getField("DEBUG").getBoolean(null) == debug)
        loader.loadClass(OpenSensorApplication::class.java.name).getDeclaredConstructor().newInstance()
    }

    /** The class file with the one constant [old] as [new], each a tag, a two byte length and ASCII. */
    private fun ByteArray.withText(old: String, new: String): ByteArray {
        fun constant(text: String) = String(byteArrayOf(1, 0, text.length.toByte()), Charsets.ISO_8859_1) + text
        val file = String(this, Charsets.ISO_8859_1)
        assertTrue("BuildConfig holds the text $old once", file.split(constant(old)).size == 2)
        return file.replace(constant(old), constant(new)).toByteArray(Charsets.ISO_8859_1)
    }

    @Test
    fun aReleaseBuildNeverFailsOnAMissedLaunch() {
        LaunchCheck.strict = true
        startApplication(debug = false)
        assertFalse(LaunchCheck.strict)
    }

    @Test
    fun aDebugBuildDoes() {
        LaunchCheck.strict = false
        startApplication(debug = true)
        assertTrue(LaunchCheck.strict)
    }
}
