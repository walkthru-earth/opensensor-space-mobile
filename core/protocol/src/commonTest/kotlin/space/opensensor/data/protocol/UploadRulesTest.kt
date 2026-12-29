package space.opensensor.data.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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

    /** The values that stac-opensensor `fixtures/upload-targets.json` accepts and refuses (draft 44, cd97d54). */
    @Test
    fun `a public endpoint is an https name with an optional port`() {
        val label = "a".repeat(63)
        for (good in listOf("", "https://data.source.coop", "https://s3.example.org:9443", "https://$label.${"b".repeat(16)}.example")) {
            assertNull(UploadRules.publicEndpoint(good), good)
        }
        for (bad in listOf("http://read.example.org", "read.example.org", "s3://sensors", "HTTPS://read.example.org")) {
            assertEquals(UploadProblem.SCHEME, UploadRules.publicEndpoint(bad), bad)
        }
        val host = "https://read.example.org"
        for (
        bad in listOf(
            "$host/", "$host/sensors", "https://user@read.example.org", "https://user:pass@read.example.org", "$host?x=1", "$host#x",
            "https://Read.example.org", "https://my_store.example.org", "https://r\u00e9ad.example.org", "https://{bucket}.example.org",
            "https://minio", "https://192.0.2.10", "https://[2001:db8::1]", "https://read.example.1com", "https://read..example.org", "$host.",
            "https://-read.example.org", "https://read-.example.org", "https://${label}a.example", "https://$label.${"b".repeat(17)}.example",
            "$host:443", "$host:0", "$host:65536", "$host:09443", "$host:", "$host ", "$host\n",
        )
        ) {
            assertNotNull(UploadRules.publicEndpoint(bad), bad)
        }
    }

    @Test
    fun `people read at source coop by the public endpoint or by the endpoint without one`() {
        assertTrue(UploadRules.readsAtSourceCoop("https://data.source.coop", "https://upload.example.org"))
        assertTrue(UploadRules.readsAtSourceCoop("", "https://data.source.coop"))
        assertTrue(UploadRules.readsAtSourceCoop("", "https://data.source.coop:443"))
        assertFalse(UploadRules.readsAtSourceCoop("https://read.example.org", "https://data.source.coop"))
        assertFalse(UploadRules.readsAtSourceCoop("", "https://upload.example.org"))
        assertFalse(UploadRules.readsAtSourceCoop("", "http://data.source.coop"))
    }

    @Test
    fun `an endpoint host of digits and dots must be a whole IPv4 literal as firmware parse_endpoint asks`() {
        assertNull(UploadRules.endpoint("http://10.0.0.1"))
        assertNull(UploadRules.endpoint("https://0.0.0.0"))
        assertNull(UploadRules.endpoint("https://255.255.255.255:9000"))
        // The firmware test_target bad list.
        for (bad in listOf("https://10.1", "https://256.1.1.1", "https://01.1.1.1", "https://1.2.3.4.5", "https://1.2.3.4.", "https://.1.2.3")) {
            assertEquals(UploadProblem.FORMAT, UploadRules.endpoint(bad), bad)
        }
        // Not only digits and dots, so a DNS name with numeric labels.
        assertNull(UploadRules.endpoint("https://10.0.0.1a"))
    }

    @Test
    fun `an endpoint port has no leading zero`() {
        assertNull(UploadRules.endpoint("https://s3.example.org:8443"))
        assertEquals(UploadProblem.FORMAT, UploadRules.endpoint("https://s3.example.org:08"))
        assertEquals(UploadProblem.FORMAT, UploadRules.endpoint("https://s3.example.org:0443"))
        assertEquals(UploadProblem.FORMAT, UploadRules.endpoint("https://s3.example.org:00"))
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
        // Firmware rfc1918_ipv4 reads the strict literal only.
        assertFalse(UploadRules.isPrivateHttp("http://010.0.0.1"))
        assertFalse(UploadRules.isPrivateHttp("http://192.168.01.1"))
        assertEquals(UploadProblem.HTTP_NOT_PRIVATE, UploadRules.endpointScheme("http://010.0.0.1", httpLan = true))
        for (wan in listOf("http://127.0.0.1", "http://169.254.1.1", "http://100.64.0.1", "http://11.0.0.1", "http://172.15.0.1")) {
            assertEquals(UploadProblem.HTTP_NOT_PRIVATE, UploadRules.endpointScheme(wan, httpLan = true), wan)
        }
    }

    @Test
    fun `region and bucket`() {
        assertNull(UploadRules.region("eu-central-1"))
        assertNull(UploadRules.region("auto"))
        assertEquals(UploadProblem.LENGTH, UploadRules.region(""))
        assertEquals(UploadProblem.CHARSET, UploadRules.region("EU"))
        val g = S3Flavor.GENERIC
        assertNull(UploadRules.bucket("my-bucket.data", g))
        assertEquals(UploadProblem.LENGTH, UploadRules.bucket("ab", g))
        assertEquals(UploadProblem.CHARSET, UploadRules.bucket("my_bucket", g))
        assertEquals(UploadProblem.FORMAT, UploadRules.bucket("-bucket", g))
        assertEquals(UploadProblem.FORMAT, UploadRules.bucket("a..b", g))
        assertEquals(UploadProblem.FORMAT, UploadRules.bucket("192.168.1.1", g))
        assertNull(UploadRules.bucket("1.2.3.4a", g))
        assertNull(UploadRules.bucket("1.2.3.4.5", g))
    }

    @Test
    fun `a bucket is refused only as a true IPv4 literal as firmware bucket_ok does`() {
        for (flavor in S3Flavor.entries) {
            assertEquals(UploadProblem.FORMAT, UploadRules.bucket("192.168.1.1", flavor))
            assertEquals(UploadProblem.FORMAT, UploadRules.bucket("0.0.0.0", flavor))
            // No IPv4 literal, so the board takes these.
            assertNull(UploadRules.bucket("999.999.999.999", flavor))
            assertNull(UploadRules.bucket("256.1.1.1", flavor))
            assertNull(UploadRules.bucket("01.1.1.1", flavor))
            assertNull(UploadRules.bucket("10.0.0", flavor))
        }
    }

    @Test
    fun `AWS refuses its reserved bucket prefixes and suffixes`() {
        val reserved = listOf("xn--abc", "sthree-abc", "amzn-s3-demo-abc", "abc-s3alias", "abc--ol-s3", "abc.mrap", "abc--x-s3", "abc--table-s3")
        for (name in reserved) {
            assertEquals(UploadProblem.BUCKET_RESERVED, UploadRules.bucket(name, S3Flavor.AWS), name)
            assertNull(UploadRules.bucket(name, S3Flavor.GENERIC), name)
        }
        assertNull(UploadRules.bucket("abc-xn--x", S3Flavor.AWS))
        assertNull(UploadRules.bucket("s3alias-abc", S3Flavor.AWS))
        assertNull(UploadRules.bucket("open.sensor", S3Flavor.AWS))
    }

    @Test
    fun `GCS refuses a bucket that starts with goog or holds google`() {
        for (name in listOf("goog-air", "googair", "my-google-air", "google")) {
            assertEquals(UploadProblem.BUCKET_RESERVED, UploadRules.bucket(name, S3Flavor.GCS), name)
            assertNull(UploadRules.bucket(name, S3Flavor.GENERIC), name)
            assertNull(UploadRules.bucket(name, S3Flavor.AWS), name)
        }
        assertNull(UploadRules.bucket("air-goog", S3Flavor.GCS))
        assertNull(UploadRules.bucket("opensensor", S3Flavor.GCS))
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
        // The end is 2030-01-01T00:00Z, 1893456000 in Unix seconds, and that second is already too late.
        assertNull(UploadRules.sas(good, 1_893_455_999L))
        assertEquals(UploadProblem.SAS_EXPIRY, UploadRules.sas(good, 1_893_456_000L))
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
    fun `every SAS part is a name and a value as firmware validate_sas splits it`() {
        val now = 1_800_000_000L
        assertNull(UploadRules.sas("sv=1&sr=c&si=a&sig=x", now))
        // A part without = or with an empty side, which the board refuses.
        assertEquals(UploadProblem.FORMAT, UploadRules.sas("sv=1&sr=c&si=a&sig=x&foo", now))
        assertEquals(UploadProblem.FORMAT, UploadRules.sas("sv=1&sr=c&si=a&sig", now))
        assertEquals(UploadProblem.FORMAT, UploadRules.sas("sv=1&sr=c&si=a&sig=", now))
        assertEquals(UploadProblem.FORMAT, UploadRules.sas("sv=1&sr=c&si=&sig=x", now))
        assertEquals(UploadProblem.FORMAT, UploadRules.sas("sv=1&sr=c&si=a&sig=x&", now))
        assertEquals(UploadProblem.FORMAT, UploadRules.sas("sv=1&&sr=c&si=a&sig=x", now))
        assertEquals(UploadProblem.FORMAT, UploadRules.sas("=1&sv=1&sr=c&si=a&sig=x", now))
        assertEquals(UploadProblem.FORMAT, UploadRules.sas("sv=1&st=1&st=2&sr=c&si=a&sig=x", now))
        // A value may hold = itself, such as a raw base64 sig.
        assertNull(UploadRules.sas("sv=1&sr=c&sp=cw&se=2030-01-01&sip=10.0.0.1-10.0.0.9&spr=https&sig=ab+c/d=", now))
    }

    @Test
    fun `a SAS end is a year from 2020 to 2099 as firmware parse_iso8601 takes`() {
        assertNull(UploadRules.sas("sv=1&sr=c&sp=w&se=2099-12-31T23:59:59Z&sig=x", null))
        assertNull(UploadRules.sas("sv=1&sr=c&sp=w&se=2020-01-01&sig=x", null))
        assertEquals(UploadProblem.SAS_EXPIRY, UploadRules.sas("sv=1&sr=c&sp=w&se=2100-01-01&sig=x", null))
        assertEquals(UploadProblem.SAS_EXPIRY, UploadRules.sas("sv=1&sr=c&sp=w&se=2019-12-31&sig=x", null))
        assertEquals(UploadProblem.SAS_EXPIRY, UploadRules.sas("sv=1&sr=c&sp=w&se=2030-02-29&sig=x", null))
        assertEquals(UploadProblem.SAS_EXPIRY, UploadRules.sas("sv=1&sr=c&sp=w&se=2030-01-01T23%3B59Z&sig=x", null))
        assertEquals(UploadProblem.SAS_EXPIRY, UploadRules.sas("sv=1&sr=c&sp=w&se=2026-12-31T23:59:59&sig=x", null))
        assertNull(UploadRules.sas("sv=1&sr=c&sp=w&se=2028-02-29T23%3a59Z&sig=x", null))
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

    /** Firmware #284 takes the header line as the pinned mbedtls PEM reader does. */
    @Test
    fun `a CA header ends its line with at most one space and one CR before it`() {
        val body = "TUlJQkV4YW1wbGVPbmx5\n-----END CERTIFICATE-----\n"
        fun pem(afterHeader: String) = "-----BEGIN CERTIFICATE-----$afterHeader$body"
        assertNull(UploadRules.caPem(pem("\n")))
        assertNull(UploadRules.caPem(pem("\r\n")))
        assertNull(UploadRules.caPem(pem(" \n")))
        assertNull(UploadRules.caPem(pem(" \r\n")))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(pem("")))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(pem("  \n")))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(pem("\t\n")))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(pem("\r")))
        // A second block is held to the same rule.
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(pem("\n") + pem("")))
    }

    /** Firmware #285 reads each body as the pinned mbedtls `mbedtls_base64_decode` does. */
    @Test
    fun `a CA body takes LF or CRLF and spaces only before a line end`() {
        fun body(text: String) = UploadRules.pemBodyBytes(text)
        // "TWFu" is three bytes, "TWE=" two.
        assertEquals(5, body("TWFu\nTWE=\n"))
        assertEquals(5, body("TWFu\r\nTWE=\r\n"))
        assertEquals(3, body("\n\r\n\nTWFu\n\n"))
        assertEquals(5, body("TWFuTWE="))
        assertEquals(3, body("TW\nFu"))
        assertEquals(2, body("TWE\n="))
        assertEquals(5, body("TWFu \nTWE="))
        assertEquals(5, body("TWFu  \r\nTWE="))
        assertEquals(5, body("TWFu\nTWE=   "))
        assertEquals(0, body("   "))
        assertEquals(5, body("TWFu\n  \nTWE="))
        assertEquals(5, body("TWFu\n \r\nTWE="))
        assertEquals(0, body(""))
        // A space inside a line, at the start of a line or of the body.
        assertNull(body("TW Fu"))
        assertNull(body("TWFu\n TWE="))
        assertNull(body(" TWFu"))
        assertNull(body("TWFu\r\n TWE="))
        // A tab anywhere.
        assertNull(body("TW\tFu"))
        assertNull(body("TWFu\t\nTWE="))
        assertNull(body("\tTWFu"))
        assertNull(body("TWFu\t"))
        assertNull(body("TWFu \t\n"))
        // A bare CR, inside, before another CR, at the end and after spaces.
        assertNull(body("TWFu\rTWE="))
        assertNull(body("TWFu\r\r\nTWE="))
        assertNull(body("TWFu\r"))
        assertNull(body("TWFu \r"))
        assertNull(body("\rTWFu"))
        // Other whitespace and characters outside the alphabet.
        assertNull(body("TWFu\u000C"))
        assertNull(body("TWFu\u000B"))
        assertNull(body("TWFu\u00A0"))
        assertNull(body("TW-u"))
        assertNull(body("TWF\u00E9"))
        // Padding and whole groups of four. Bits below the last byte are ignored.
        assertEquals(1, body("TQ=="))
        assertEquals(1, body("TR=="))
        assertNull(body("TQ==="))
        assertNull(body("T==="))
        assertNull(body("TQ==TWFu"))
        assertNull(body("TQ=a"))
        assertNull(body("TWF"))
        assertNull(body("TWFuT"))
        assertNull(body("TWFuTQ="))
    }

    @Test
    fun `a CA with a tab or a bare CR or a space inside a body line is refused`() {
        val line = "TUlJQkV4YW1wbGVPbmx5"
        fun pem(body: String) = "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"
        assertNull(UploadRules.caPem(pem("$line\n$line")))
        assertNull(UploadRules.caPem(pem("$line\n$line").replace("\n", "\r\n")))
        assertNull(UploadRules.caPem(pem("$line  \n$line  ")))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(pem("$line\t\n$line")))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(pem("${line.dropLast(4)}\r${line.takeLast(4)}")))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(pem("${line.dropLast(4)} ${line.takeLast(4)}")))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(pem("$line\n $line")))
        // Only space, tab, CR and LF may stand around the blocks, as on the board.
        assertNull(UploadRules.caPem("\t\r\n " + pem(line) + "\t" + pem(line) + " \r\n"))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem(pem(line) + "\u000C"))
        assertEquals(UploadProblem.CA_FORMAT, UploadRules.caPem("\u00A0" + pem(line)))
    }
}
