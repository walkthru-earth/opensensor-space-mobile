package space.opensensor.model

import kotlin.test.Test
import kotlin.test.assertTrue

/** A test build is strict without setting anything. The browser cannot tell, so a web app sets it. */
class LaunchCheckDefaultTest {
    @Test
    fun aTestBuildIsStrict() = assertTrue(strictByDefault)
}
