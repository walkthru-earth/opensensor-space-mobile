package space.opensensor.data.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The upload request shapes, order and size limits of the firmware "Request shapes" rules. */
class UploadRequestsTest {
    private val keyId = "EXAMPLEKEYID"
    private val secret = "example-secret-placeholder"
    private val scKey = "sck_EXAMPLEKEYEXAMPLEKEYEXAMPLE00003Kr3e"

    private fun ready(draft: UploadDraft, stored: UploadTarget? = null, owner: String? = "Example Org"): UploadPlan.Ready =
        assertIs<UploadPlan.Ready>(UploadRequests.plan(draft, stored, owner, NOW))

    private fun lines(patch: ConfigPatch): List<String> = patch.encode().trimEnd('\n').split('\n')

    private fun assertShapes(requests: List<ConfigPatch>) {
        for (r in requests) {
            assertTrue(r.isUpload, "$r mixes prefixes")
            assertTrue(r.encode().encodeToByteArray().size <= UploadRequests.BODY_MAX, "$r is too long")
            lines(r).forEach { assertTrue(it.encodeToByteArray().size <= UploadRequests.LINE_MAX) }
            assertTrue(r.keys.count { it.endsWith(".add") } <= 1)
            assertEquals(r.keys.size, r.keys.toSet().size)
        }
        assertEquals(ConfigFields.UP_COMMIT, requests.last().keys.last())
        requests.dropLast(1).forEach { assertFalse(ConfigFields.UP_COMMIT in it.keys) }
    }

    @Test
    fun `an AWS target sends kind and flavour first then the secrets with the commit`() {
        val plan = ready(UploadDraft(UploadKind.S3, S3Flavor.AWS, region = "eu-central-1", bucket = "example-bucket", style = S3Style.VIRTUAL, prefix = "dev", keyId = keyId, secret = secret))
        assertShapes(plan.requests)
        assertEquals(2, plan.requests.size)
        val draft = plan.requests.first()
        assertEquals(listOf("up.kind", "up.s3.flavor"), draft.keys.take(2))
        assertFalse(draft.carriesSecret)
        assertFalse("up.endpoint" in draft.keys, "aws takes no endpoint")
        assertFalse("up.s3.http_lan" in draft.keys)
        assertTrue("up.s3.style" in draft.keys)
        assertEquals(listOf("up.s3.key_id", "up.s3.secret", "up.commit"), plan.requests.last().keys)
        assertTrue(plan.carriesSecret)
    }

    @Test
    fun `gcs never sends a style or an endpoint`() {
        val plan = ready(UploadDraft(UploadKind.S3, S3Flavor.GCS, region = "auto", bucket = "example-bucket", keyId = keyId, secret = secret))
        val keys = plan.requests.flatMap { it.keys }
        assertFalse("up.s3.style" in keys)
        assertFalse("up.endpoint" in keys)
    }

    @Test
    fun `a generic http endpoint to a private address sends http_lan`() {
        val plan = ready(UploadDraft(UploadKind.S3, S3Flavor.GENERIC, endpoint = "http://192.168.1.20:9000", httpLan = true, bucket = "things", keyId = keyId, secret = secret))
        assertTrue("up.s3.http_lan=1" in lines(plan.requests.first()))
        val https = ready(UploadDraft(UploadKind.S3, endpoint = "https://s3.example.org", httpLan = true, bucket = "things", keyId = keyId, secret = secret))
        assertTrue("up.s3.http_lan=0" in lines(https.requests.first()))
    }

    @Test
    fun `source coop sends its four keys and the key last`() {
        val plan = ready(UploadDraft(UploadKind.SOURCE_COOP, scAccount = "example", scProduct = "intake", scServiceAccount = "example--board", scKey = scKey))
        assertShapes(plan.requests)
        assertEquals(listOf("up.kind"), plan.requests.first().keys.take(1))
        assertFalse("up.s3.flavor" in plan.requests.first().keys)
        assertEquals(listOf("up.sc.key", "up.commit"), plan.requests.last().keys)
    }

    /** The Commit shape takes one `up.on` line, after `up.commit=1`. */
    @Test
    fun `a target that needs a new confirmation turns upload off with the commit`() {
        val draft = UploadDraft(UploadKind.SOURCE_COOP, scAccount = "example", scProduct = "intake", scServiceAccount = "example--board", scKey = scKey)
        val plan = assertIs<UploadPlan.Ready>(UploadRequests.plan(draft, null, null, NOW, turnOff = true))
        assertEquals(listOf("up.sc.key", "up.commit", "up.on"), plan.requests.last().keys)
        assertTrue("up.on=0" in lines(plan.requests.last()))
        assertTrue(plan.requests.dropLast(1).none { "up.on" in it.keys })
    }

    @Test
    fun `a long SAS goes in parts one add per request before a bare commit`() {
        val sas = "sv=2025-01-05&sr=c&si=thing-1&spr=https&sig=" + "A".repeat(400)
        val plan = ready(UploadDraft(UploadKind.AZURE_SAS, azAccount = "exampleacct", azContainer = "things", sas = sas))
        assertShapes(plan.requests)
        val sasRequests = plan.requests.filter { it.carriesSecret }
        assertEquals(listOf(listOf("up.az.sas"), listOf("up.az.sas.add")), sasRequests.map { it.keys })
        assertEquals(listOf("up.commit"), plan.requests.last().keys)
        val sent = sasRequests.joinToString("") { lines(it).single().substringAfter('=') }
        assertEquals(sas, sent)
    }

    @Test
    fun `a CA goes as base64 parts the first in a draft and each add alone`() {
        val body = "TUlJQkV4YW1wbGVPbmx5".repeat(40)
        val pem = "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"
        val plan = ready(UploadDraft(UploadKind.S3, endpoint = "https://s3.example.org", bucket = "things", ca = CaChange.Replace(pem), keyId = keyId, secret = secret))
        assertShapes(plan.requests)
        val b64 = UploadRules.caBase64(pem)
        val parts = plan.requests.flatMap { r -> lines(r).filter { it.startsWith("up.ca") } }
        assertEquals(b64, parts.joinToString("") { it.substringAfter('=') })
        assertTrue(parts.first().startsWith("up.ca="))
        assertTrue(parts.drop(1).all { it.startsWith("up.ca.add=") })
        plan.requests.filter { "up.ca.add" in it.keys }.forEach { assertEquals(listOf("up.ca.add"), it.keys) }
    }

    @Test
    fun `a full target is packed into requests within the size limit`() {
        val plan = ready(
            UploadDraft(
                UploadKind.S3,
                endpoint = "https://" + "e".repeat(60) + "." + "e".repeat(45) + ".example.org",
                region = "r".repeat(32),
                bucket = "b".repeat(63),
                prefix = "p".repeat(128),
                sourceUrl = "https://example.org/" + "s".repeat(70),
                hostName = "H".repeat(64),
                hostUrl = "https://example.org/" + "h".repeat(70),
                keyId = "K".repeat(128),
                secret = "S".repeat(128),
            ),
        )
        assertShapes(plan.requests)
        assertTrue(plan.requests.size >= 3)
        assertEquals(listOf("up.kind", "up.s3.flavor"), plan.requests.first().keys.take(2))
        plan.requests.drop(1).forEach { assertFalse("up.kind" in it.keys) }
    }

    @Test
    fun `secrets of the same target can be kept a new kind or flavour needs them again`() {
        val stored = UploadTarget(kind = UploadKind.S3, s3 = S3Target(flavor = S3Flavor.AWS, keyIdSet = true, secretSet = true))
        val same = UploadDraft(UploadKind.S3, S3Flavor.AWS, region = "eu-central-1", bucket = "example-bucket", prefix = "dev")
        val plan = ready(same, stored)
        assertFalse(plan.carriesSecret)
        assertEquals(listOf("up.commit"), plan.requests.last().keys)
        assertFalse(UploadRequests.startsFresh(same, stored))

        val flavour = same.copy(flavor = S3Flavor.GENERIC, endpoint = "https://s3.example.org")
        assertTrue(UploadRequests.startsFresh(flavour, stored))
        val invalid = assertIs<UploadPlan.Invalid>(UploadRequests.plan(flavour, stored, null, NOW))
        assertEquals(UploadProblem.REQUIRED, invalid.problems[UploadField.KEY_ID])
        assertEquals(UploadProblem.REQUIRED, invalid.problems[UploadField.SECRET])

        val unsetOnBoard = stored.copy(s3 = stored.s3!!.copy(secretSet = false))
        val missing = assertIs<UploadPlan.Invalid>(UploadRequests.plan(same, unsetOnBoard, null, NOW))
        assertEquals(setOf(UploadField.SECRET), missing.problems.keys)
    }

    @Test
    fun `another endpoint host needs the keys again and keeps the CA rules of the same target`() {
        val stored = UploadTarget(
            kind = UploadKind.S3,
            endpoint = "https://s3.eu-central-003.backblazeb2.com",
            s3 = S3Target(flavor = S3Flavor.GENERIC, keyIdSet = true, secretSet = true),
            caSet = true,
        )
        val same = UploadDraft(UploadKind.S3, endpoint = "https://s3.eu-central-003.backblazeb2.com", region = "eu-central-003", bucket = "things", prefix = "dev")
        assertFalse(UploadRequests.keysRenewed(same, stored), "the same host keeps the keys")
        assertFalse(ready(same, stored).carriesSecret)

        val moved = same.copy(endpoint = "https://s3.eu-central-1.wasabisys.com", region = "eu-central-1")
        assertTrue(UploadRequests.keysRenewed(moved, stored))
        assertFalse(UploadRequests.startsFresh(moved, stored), "the board keeps its CA, so a clear is still sent")
        val invalid = assertIs<UploadPlan.Invalid>(UploadRequests.plan(moved, stored, null, NOW))
        assertEquals(UploadProblem.REQUIRED, invalid.problems[UploadField.KEY_ID])
        assertEquals(UploadProblem.REQUIRED, invalid.problems[UploadField.SECRET])
        val cleared = ready(moved.copy(keyId = "EXAMPLEKEYID", secret = "example-secret", ca = CaChange.Clear), stored)
        assertEquals("", cleared.requests.first().encode().lines().first { it.startsWith("up.ca=") }.substringAfter('='))
    }

    /**
     * Firmware #284. A generic endpoint change over LAN, serial or a link that may not carry secrets
     * erases the stored keys, and page 8 reads back incomplete. The form then asks for both keys,
     * which only bonded Bluetooth may send.
     */
    @Test
    fun `a generic target whose keys the board dropped asks for both keys again`() {
        val dropped = UploadTarget.parse(
            """{"up":{"on":1,"kind":"s3","complete":0,"draft":0,"gen":5,"create_only":"auto","ca_set":0,"ca_sha256":"",""" +
                """"s3":{"flavor":"generic","region":"eu-central-1","bucket":"things","style":"path","http_lan":0,"key_id_set":0,"secret_set":0}}}""",
            page9 = """{"up":{"endpoint":"https://s3.eu-central-1.wasabisys.com"}}""",
        )
        assertEquals(false, dropped.complete)
        val draft = assertNotNull(UploadDraft.of(dropped))
        assertFalse(UploadRequests.keysRenewed(draft, dropped), "the endpoint is the stored one")
        val invalid = assertIs<UploadPlan.Invalid>(UploadRequests.plan(draft, dropped, null, NOW))
        assertEquals(UploadProblem.REQUIRED, invalid.problems[UploadField.KEY_ID])
        assertEquals(UploadProblem.REQUIRED, invalid.problems[UploadField.SECRET])
        val keyed = ready(draft.copy(keyId = keyId, secret = secret), dropped)
        assertTrue(keyed.carriesSecret)
        assertShapes(keyed.requests)
    }

    private fun page9(json: String) = UploadTarget.parse("""{"up":{"on":0,"kind":null,"complete":0,"draft":0,"gen":0}}""", page9 = """{"up":$json}""")

    private val gateway = UploadDraft(
        UploadKind.S3,
        endpoint = "https://upload.example.org",
        publicEndpoint = "https://data.source.coop",
        region = "us-west-2",
        bucket = "my-org",
        prefix = "air/dev",
        keyId = keyId,
        secret = secret,
    )

    /** Firmware that does not know the key refuses it, and would name the upload endpoint as the public one. */
    @Test
    fun `a public endpoint goes only to a board that shows it on page 9`() {
        val old = page9("""{"endpoint":""}""")
        assertNull(old.publicEndpoint)
        val refused = assertIs<UploadPlan.Invalid>(UploadRequests.plan(gateway, old, null, NOW))
        assertEquals(mapOf(UploadField.PUBLIC_ENDPOINT to UploadProblem.NEEDS_UPDATE), refused.problems)
        assertTrue(ready(gateway.copy(publicEndpoint = ""), old).requests.none { "up.public_endpoint" in it.keys })

        val board = page9("""{"endpoint":"","public_endpoint":""}""")
        assertEquals("", board.publicEndpoint)
        val plan = ready(gateway, board)
        assertShapes(plan.requests)
        assertTrue(plan.requests.any { "up.public_endpoint=https://data.source.coop" in lines(it) })
        assertTrue(ready(gateway.copy(publicEndpoint = ""), board).requests.any { "up.public_endpoint=" in lines(it) }, "empty clears an old one")
        val aws = ready(UploadDraft(UploadKind.S3, S3Flavor.AWS, bucket = "example-bucket", publicEndpoint = "https://read.example.org", keyId = keyId, secret = secret), board)
        assertTrue(aws.requests.none { "up.public_endpoint" in it.keys })
        assertNull(page9("""{"endpoint":"","public_endpoint":"http://read.example.org"}""").publicEndpoint)
    }

    @Test
    fun `source coop needs a prefix as its first segment is the product`() {
        val board = page9("""{"endpoint":"","public_endpoint":""}""")
        for (draft in listOf(gateway.copy(prefix = ""), gateway.copy(endpoint = "https://data.source.coop", publicEndpoint = "", prefix = ""))) {
            assertEquals(mapOf(UploadField.PREFIX to UploadProblem.REQUIRED), assertIs<UploadPlan.Invalid>(UploadRequests.plan(draft, board, null, NOW)).problems)
        }
        ready(gateway.copy(publicEndpoint = "https://read.example.org", prefix = ""), board)
    }

    /** The board sends nothing to the public endpoint, so the keys stay. */
    @Test
    fun `another public endpoint keeps the keys`() {
        val stored = page9("""{"endpoint":"https://upload.example.org","public_endpoint":""}""")
            .copy(kind = UploadKind.S3, s3 = S3Target(flavor = S3Flavor.GENERIC, keyIdSet = true, secretSet = true))
        assertFalse(ready(gateway.copy(keyId = null, secret = null), stored).carriesSecret)
    }

    /** Firmware 109afb3 `Config::commit` drops the keys when the endpoint text changes at all. */
    @Test
    fun `any change to the endpoint text asks for the keys again`() {
        val endpoint = "https://10.0.0.5:9000"
        val stored = UploadTarget(kind = UploadKind.S3, endpoint = endpoint, s3 = S3Target(flavor = S3Flavor.GENERIC, keyIdSet = true, secretSet = true))
        val same = UploadDraft(UploadKind.S3, endpoint = endpoint, region = "us-east-1", bucket = "things", prefix = "dev")
        assertFalse(UploadRequests.keysRenewed(same, stored))
        for (moved in listOf("http://10.0.0.5:9000", "https://10.0.0.5:9001", "https://10.0.0.5:9000/", "HTTPS://10.0.0.5:9000")) {
            assertTrue(UploadRequests.keysRenewed(same.copy(endpoint = moved, httpLan = moved.startsWith("http:")), stored), moved)
        }
        val http = assertIs<UploadPlan.Invalid>(UploadRequests.plan(same.copy(endpoint = "http://10.0.0.5:9000", httpLan = true), stored, null, NOW))
        assertEquals(UploadProblem.REQUIRED, http.problems[UploadField.KEY_ID])
        assertEquals(UploadProblem.REQUIRED, http.problems[UploadField.SECRET])
    }

    @Test
    fun `an empty secret is never sent`() {
        val stored = UploadTarget(kind = UploadKind.S3, s3 = S3Target(flavor = S3Flavor.AWS, keyIdSet = true, secretSet = true))
        val invalid = assertIs<UploadPlan.Invalid>(UploadRequests.plan(UploadDraft(UploadKind.S3, S3Flavor.AWS, bucket = "example-bucket", secret = ""), stored, null, NOW))
        assertEquals(UploadProblem.REQUIRED, invalid.problems[UploadField.SECRET])
    }

    @Test
    fun `the commit checks name each field the board would name`() {
        val invalid = assertIs<UploadPlan.Invalid>(
            UploadRequests.plan(UploadDraft(UploadKind.S3, endpoint = "http://8.8.8.8", httpLan = true, bucket = "my.bucket", style = S3Style.VIRTUAL, prefix = "/x", hostName = "Other Network"), null, "Example Org", NOW),
        )
        assertEquals(UploadProblem.HTTP_NOT_PRIVATE, invalid.problems[UploadField.HTTP_LAN])
        assertEquals(UploadProblem.VIRTUAL_REFUSED, invalid.problems[UploadField.STYLE])
        assertEquals(UploadProblem.FORMAT, invalid.problems[UploadField.PREFIX])
        assertEquals(UploadProblem.REQUIRED, invalid.problems[UploadField.HOST_URL])
        assertEquals(UploadProblem.REQUIRED, invalid.problems[UploadField.SOURCE_URL])
        assertEquals(UploadField.entries.filter { it in invalid.problems }, invalid.problems.keys.toList(), "commit check order")
    }

    @Test
    fun `the bucket check takes the draft flavour`() {
        val aws = assertIs<UploadPlan.Invalid>(UploadRequests.plan(UploadDraft(UploadKind.S3, S3Flavor.AWS, bucket = "xn--things", keyId = keyId, secret = secret), null, null, NOW))
        assertEquals(UploadProblem.BUCKET_RESERVED, aws.problems[UploadField.BUCKET])
        val gcs = assertIs<UploadPlan.Invalid>(UploadRequests.plan(UploadDraft(UploadKind.S3, S3Flavor.GCS, region = "auto", bucket = "my-google-air", keyId = keyId, secret = secret), null, null, NOW))
        assertEquals(UploadProblem.BUCKET_RESERVED, gcs.problems[UploadField.BUCKET])
        ready(UploadDraft(UploadKind.S3, endpoint = "https://s3.example.org", bucket = "xn--things", keyId = keyId, secret = secret))
        ready(UploadDraft(UploadKind.S3, endpoint = "https://s3.example.org", bucket = "999.999.999.999", keyId = keyId, secret = secret))
    }

    @Test
    fun `the owner hosting the bucket is not a mirror`() {
        assertFalse(UploadRequests.isMirror("", "Example Org"))
        assertFalse(UploadRequests.isMirror(" example org ", "Example Org"))
        assertTrue(UploadRequests.isMirror("Other Network", "Example Org"))
        assertTrue(UploadRequests.isMirror("Other Network", null))
    }

    @Test
    fun `clearing the CA sends an empty up ca`() {
        val stored = UploadTarget(kind = UploadKind.S3, endpoint = "https://s3.example.org", caSet = true, s3 = S3Target(flavor = S3Flavor.GENERIC, keyIdSet = true, secretSet = true))
        val plan = ready(UploadDraft(UploadKind.S3, endpoint = "https://s3.example.org", bucket = "things", ca = CaChange.Clear), stored)
        assertTrue(plan.requests.any { "up.ca=" in lines(it) })
    }

    @Test
    fun `actions and on go alone`() {
        assertEquals("up.forget=1\n", UploadRequests.action(UploadAction.FORGET).encode())
        assertEquals("up.test=1\n", UploadRequests.action(UploadAction.TEST).encode())
        assertEquals("up.discard=1\n", UploadRequests.action(UploadAction.DISCARD).encode())
        assertEquals("up.on=1\n", UploadRequests.on(true).encode())
        assertEquals("up.on=0\n", UploadRequests.on(false).encode())
    }

    @Test
    fun `upload keys never share a request with another prefix`() {
        assertFailsWith<IllegalStateException> {
            ConfigPatch.build {
                wifiOn(true)
                upload(ConfigFields.UP_ON, "1")
            }
        }
    }

    @Test
    fun `the error detail names the field`() {
        assertEquals(UploadField.AZ_SAS, UploadField.ofDetail("up.az.sas.add"))
        assertEquals(UploadField.CA, UploadField.ofDetail("up.ca"))
        assertEquals(null, UploadField.ofDetail("up-shape"))
    }

    @Test
    fun `a draft never prints its secrets`() {
        val text = UploadDraft(UploadKind.S3, keyId = keyId, secret = secret).toString()
        assertFalse(keyId in text)
        assertFalse(secret in text)
        assertFalse("TUlJ" in CaChange.Replace("-----BEGIN CERTIFICATE-----TUlJ").toString())
    }

    private companion object {
        const val NOW = 1_800_000_000L
    }
}
