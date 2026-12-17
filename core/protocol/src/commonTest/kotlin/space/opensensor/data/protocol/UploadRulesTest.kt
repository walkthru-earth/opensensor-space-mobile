package space.opensensor.data.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The `up.` value rules, mirrored from the firmware Keys table. Every value here is a placeholder. */
class UploadRulesTest {
    @Test
    fun prefix() {
        assertNull(UploadRules.prefix(""))
        assertNull(UploadRules.prefix("dev"))
        assertNull(UploadRules.prefix("opensensor-space/dev/Board_1.x"))
        assertEquals(UploadProblem.FORMAT, UploadRules.prefix("/dev"))
        assertEquals(UploadProblem.FORMAT, UploadRules.prefix("dev/"))
        assertEquals(UploadProblem.FORMAT, UploadRules.prefix("a//b"))
        assertEquals(UploadProblem.FORMAT, UploadRules.prefix("_probe"))
        assertEquals(UploadProblem.FORMAT, UploadRules.prefix("a/.hidden"))
        assertEquals(UploadProblem.CHARSET, UploadRules.prefix("thing=1"))
        assertEquals(UploadProblem.CHARSET, UploadRules.prefix(" dev"))
        assertEquals(UploadProblem.LENGTH, UploadRules.prefix("a".repeat(129)))
        assertNull(UploadRules.prefix("a".repeat(128)))
    }

    @Test
    fun endpoint() {
        assertNull(UploadRules.endpoint(""))
        assertNull(UploadRules.endpoint("https://s3.example.org"))
        assertNull(UploadRules.endpoint("https://minio.example.org:9000"))
        assertNull(UploadRules.endpoint("http://192.168.1.20:9000"))
        assertEquals(UploadProblem.SCHEME, UploadRules.endpoint("ftp://example.org"))
        assertEquals(UploadProblem.SCHEME, UploadRules.endpoint("example.org"))
        assertEquals(UploadProblem.CHARSET, UploadRules.endpoint("https://S3.Example.org"))
        assertEquals(UploadProblem.CHARSET, UploadRules.endpoint("https://example.org/path"))
        assertEquals(UploadProblem.CHARSET, UploadRules.endpoint("https://{bucket}.example.org"))
        assertEquals(UploadProblem.FORMAT, UploadRules.endpoint("https://-bad.example.org"))
        assertEquals(UploadProblem.FORMAT, UploadRules.endpoint("https://example.org:0"))
        assertEquals(UploadProblem.FORMAT, UploadRules.endpoint("https://example.org:65536"))
        assertEquals(UploadProblem.FORMAT, UploadRules.endpoint("https://example.org:"))
        assertEquals(UploadProblem.FORMAT, UploadRules.endpoint("https://"))
        assertEquals(UploadProblem.LENGTH, UploadRules.endpoint("https://" + "a".repeat(121)))
    }

    @Test
    fun `plain http only to a private IPv4 literal with the flag`() {
        assertNull(UploadRules.endpointScheme("https://example.org", httpLan = false))
        assertNull(UploadRules.endpointScheme("http://10.0.0.5", httpLan = true))
        assertNull(UploadRules.endpointScheme("http://172.16.0.1:9000", httpLan = true))
        assertNull(UploadRules.endpointScheme("http://172.31.255.255", httpLan = true))
        assertNull(UploadRules.endpointScheme("http://192.168.0.2", httpLan = true))
        assertEquals(UploadProblem.HTTP_NOT_PRIVATE, UploadRules.endpointScheme("http://192.168.0.2", httpLan = false))
        assertEquals(UploadProblem.HTTP_NOT_PRIVATE, UploadRules.endpointScheme("http://172.32.0.1", httpLan = true))
        assertEquals(UploadProblem.HTTP_NOT_PRIVATE, UploadRules.endpointScheme("http://8.8.8.8", httpLan = true))
        assertEquals(UploadProblem.HTTP_NOT_PRIVATE, UploadRules.endpointScheme("http://minio.lan", httpLan = true))
        assertTrue(UploadRules.isPrivateHttp("http://10.1.2.3:9000"))
        assertFalse(UploadRules.isPrivateHttp("https://10.1.2.3"))
    }

    @Test
    fun `region and bucket`() {
        assertNull(UploadRules.region("eu-central-1"))
        assertNull(UploadRules.region("auto"))
        assertEquals(UploadProblem.LENGTH, UploadRules.region(""))
        assertEquals(UploadProblem.CHARSET, UploadRules.region("EU"))
        assertNull(UploadRules.bucket("my-bucket.data"))
        assertEquals(UploadProblem.LENGTH, UploadRules.bucket("ab"))
        assertEquals(UploadProblem.CHARSET, UploadRules.bucket("my_bucket"))
        assertEquals(UploadProblem.FORMAT, UploadRules.bucket("-bucket"))
        assertEquals(UploadProblem.FORMAT, UploadRules.bucket("a..b"))
        assertEquals(UploadProblem.FORMAT, UploadRules.bucket("192.168.1.1"))
        assertEquals(UploadProblem.FORMAT, UploadRules.bucket("999.999.999.999"))
        assertNull(UploadRules.bucket("1.2.3.4a"))
        assertNull(UploadRules.bucket("1.2.3.4.5"))
    }

    @Test
    fun `virtual host style is refused for a dotted bucket or an IPv4 endpoint`() {
        assertNull(UploadRules.style(S3Style.VIRTUAL, "bucket", "https://s3.example.org"))
        assertEquals(UploadProblem.VIRTUAL_REFUSED, UploadRules.style(S3Style.VIRTUAL, "my.bucket", ""))
        assertEquals(UploadProblem.VIRTUAL_REFUSED, UploadRules.style(S3Style.VIRTUAL, "bucket", "http://192.168.1.2:9000"))
        assertNull(UploadRules.style(S3Style.PATH, "my.bucket", "http://192.168.1.2"))
    }

    @Test
    fun `access keys are printable ASCII without space never trimmed`() {
        assertNull(UploadRules.keyId("EXAMPLEKEYID"))
        assertEquals(UploadProblem.LENGTH, UploadRules.keyId("ab"))
        assertEquals(UploadProblem.CHARSET, UploadRules.keyId("EXAMPLE KEY"))
        assertEquals(UploadProblem.CHARSET, UploadRules.keyId("EXAMPLEKEY "))
        assertEquals(UploadProblem.KEY_ID_SEPARATOR, UploadRules.keyId("EXAMPLE/KEYID"))
        assertEquals(UploadProblem.KEY_ID_SEPARATOR, UploadRules.keyId("EXAMPLE,KEYID"))
        assertEquals(UploadProblem.KEY_ID_SEPARATOR, UploadRules.keyId("/EXAMPLEKEYID"))
        assertNull(UploadRules.keyId("EXAMPLE-KEY_ID.+=@!~"))
        assertNull(UploadRules.secret("example-secret-placeholder"))
        assertEquals(UploadProblem.LENGTH, UploadRules.secret("short"))
        assertEquals(UploadProblem.LENGTH, UploadRules.secret("x".repeat(129)))
        assertEquals(UploadProblem.CHARSET, UploadRules.secret("exampleé-secret"))
    }

    @Test
    fun `source coop names`() {
        assertNull(UploadRules.scAccount("example-org"))
        assertEquals(UploadProblem.FORMAT, UploadRules.scAccount("example--org"))
        assertEquals(UploadProblem.LENGTH, UploadRules.scAccount("ab"))
        assertNull(UploadRules.scProduct("p"))
        assertNull(UploadRules.scServiceAccount("example--board-1"))
        assertEquals(UploadProblem.FORMAT, UploadRules.scServiceAccount("example-board"))
        assertEquals(UploadProblem.FORMAT, UploadRules.scServiceAccount("e--board"))
        assertEquals(UploadProblem.FORMAT, UploadRules.scServiceAccount("example--bo--ard"))
        assertEquals(UploadProblem.CHARSET, UploadRules.scServiceAccount("Example--board"))
    }

    @Test
    fun `the sck key checksum is the base62 CRC-32 of its 30 characters`() {
        val random = "EXAMPLEKEYEXAMPLEKEYEXAMPLE000"
        // Computed independently with Python zlib.crc32 and base62 0-9A-Za-z.
        assertEquals("03Kr3e", UploadRules.scChecksum(random))
        val key = "sck_" + random + "03Kr3e"
        assertNull(UploadRules.scKey(key))
        assertEquals(UploadProblem.CHECKSUM, UploadRules.scKey("sck_" + random + "03Kr3f"))
        assertEquals(UploadProblem.LENGTH, UploadRules.scKey(key.dropLast(1)))
        assertEquals(UploadProblem.LENGTH, UploadRules.scKey("$key "))
        assertEquals(UploadProblem.FORMAT, UploadRules.scKey("abc_" + random + "03Kr3e"))
        assertEquals(UploadProblem.CHARSET, UploadRules.scKey("sck_" + random.dropLast(1) + "-03Kr3e"))
    }

    @Test
    fun `azure names`() {
        assertNull(UploadRules.azAccount("exampleacct"))
        assertEquals(UploadProblem.CHARSET, UploadRules.azAccount("example-acct"))
        assertNull(UploadRules.azContainer("things-1"))
        assertEquals(UploadProblem.FORMAT, UploadRules.azContainer("things--1"))
    }

    @Test
    fun `a container SAS passes the commit rules`() {
        val now = 1_800_000_000L
        val good = "sv=2025-01-05&sr=c&si=thing-1&sig=EXAMPLESIG%3D&spr=https&se=2030-01-01T00%3A00Z"
        assertNull(UploadRules.sas(good, now))
        assertNull(UploadRules.sas("sv=2025-01-05&sr=c&sp=acw&se=2030-01-01&sig=EXAMPLE", now))
        assertNull(UploadRules.sas("sv=2025-01-05&sr=c&sp=w&se=2030-01-01T00:00:00Z&sig=EXAMPLE", now))
        assertEquals(1893456000L, UploadRules.sasExpiryOf(good))
    }

    @Test
    fun `a SAS the board would refuse is refused`() {
        val now = 1_800_000_000L
        assertEquals(UploadProblem.LENGTH, UploadRules.sas("", now))
        assertEquals(UploadProblem.CHARSET, UploadRules.sas("?sv=1&sr=c&si=a&sig=x", now))
        assertEquals(UploadProblem.FORMAT, UploadRules.sas("sv=1&sv=2&sr=c&si=a&sig=x", now))
        assertEquals(UploadProblem.SAS_SCOPE, UploadRules.sas("sv=1&sr=b&si=a&sig=x", now))
        assertEquals(UploadProblem.SAS_SCOPE, UploadRules.sas("sr=c&si=a&sig=x", now))
        assertEquals(UploadProblem.SAS_SCOPE, UploadRules.sas("sv=1&sr=c&si=a&sig=x&ss=b&srt=c", now))
        assertEquals(UploadProblem.SAS_SCOPE, UploadRules.sas("sv=1&sr=c&si=a&sig=x&skoid=k", now))
        assertEquals(UploadProblem.SAS_PERMISSIONS, UploadRules.sas("sv=1&sr=c&sp=racw&se=2030-01-01&sig=x", now))
        assertEquals(UploadProblem.SAS_PERMISSIONS, UploadRules.sas("sv=1&sr=c&sp=ac&se=2030-01-01&sig=x", now))
        assertEquals(UploadProblem.SAS_PERMISSIONS, UploadRules.sas("sv=1&sr=c&sp=wc&se=2030-01-01&sig=x", now))
        assertEquals(UploadProblem.SAS_PERMISSIONS, UploadRules.sas("sv=1&sr=c&sp=acwd&se=2030-01-01&sig=x", now))
        assertEquals(UploadProblem.SAS_EXPIRY, UploadRules.sas("sv=1&sr=c&sp=w&se=2030-13-01&sig=x", now))
        assertEquals(UploadProblem.SAS_EXPIRY, UploadRules.sas("sv=1&sr=c&sp=w&se=2020-01-01&sig=x", now))
        assertEquals(UploadProblem.SAS_POLICY, UploadRules.sas("sv=1&sr=c&sp=w&sig=x", now))
        assertEquals(UploadProblem.SAS_PROTOCOL, UploadRules.sas("sv=1&sr=c&si=a&sig=x&spr=http", now))
        assertNull(UploadRules.sas("sv=1&sr=c&sp=w&se=2020-01-01&sig=x", null))
    }

    @Test
    fun `links and host names follow the owner rules`() {
        assertNull(UploadRules.httpsLink(""))
        assertNull(UploadRules.httpsLink("https://example.org/thing"))
        assertEquals(UploadProblem.SCHEME, UploadRules.httpsLink("http://example.org"))
        assertEquals(UploadProblem.FORMAT, UploadRules.httpsLink("https://user@example.org"))
        assertEquals(UploadProblem.LENGTH, UploadRules.httpsLink("https://" + "a".repeat(90)))
        assertNull(UploadRules.hostName("Example Network"))
        assertEquals(UploadProblem.LENGTH, UploadRules.hostName("n".repeat(65)))
        assertEquals(UploadProblem.CHARSET, UploadRules.hostName("bad\nname"))
    }

    @Test
    fun `a CA is one or two PEM certificates and nothing else`() {
        val cert = "-----BEGIN CERTIFICATE-----\nTUlJQkV4YW1wbGVPbmx5\n-----END CERTIFICATE-----\n"
        assertNull(UploadRules.caPem(cert))
        assertNull(UploadRules.caPem(cert + cert))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(cert + cert + cert))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem("junk\n$cert"))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem("-----BEGIN CERTIFICATE-----\n-----END CERTIFICATE-----"))
        assertEquals(UploadProblem.LENGTH, UploadRules.caPem(""))
        assertEquals(UploadProblem.LENGTH, UploadRules.caPem(cert + " ".repeat(4096)))
        assertEquals("LS0tLS1CRUdJTg==", UploadRules.caBase64("-----BEGIN"))
    }
}
