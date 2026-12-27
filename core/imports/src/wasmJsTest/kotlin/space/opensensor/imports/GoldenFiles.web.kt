package space.opensensor.imports

import space.opensensor.webtest.webFixtureBytes

actual fun goldenFile(path: String): ByteArray = webFixtureBytes(path)
