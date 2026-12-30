package space.opensensor.publicfeed

import space.opensensor.webtest.webFixtureBytes

actual fun fixtureBytes(path: String): ByteArray = webFixtureBytes(path)
