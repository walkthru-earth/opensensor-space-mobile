package space.opensensor.stac

import space.opensensor.webtest.webFixtureBytes

actual fun stacFile(path: String): ByteArray = webFixtureBytes(path)
