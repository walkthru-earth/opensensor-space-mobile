package space.opensensor.data.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** GET_CONFIG pages 8 to 12, the upload target and its status (firmware decision 0006). */
class UploadTargetTest {
    private val awsPage8 = """{"up":{"on":1,"kind":"s3","complete":1,"draft":0,"gen":3,"create_only":"auto","ca_set":0,"ca_sha256":"",""" +
        """"s3":{"flavor":"aws","region":"eu-central-1","bucket":"example-bucket","style":"virtual","http_lan":0,"key_id_set":1,"secret_set":1}}}"""

    @Test
    fun `the contract examples parse`() {
        val aws = UploadTarget.parse(
            awsPage8,
            page9 = """{"up":{"endpoint":""}}""",
            page10 = """{"up":{"prefix":"opensensor","source_url":""}}""",
            page12 = """{"up":{"host_name":"","host_url":""}}""",
        )
        assertEquals(true, aws.on)
        assertEquals(UploadKind.S3, aws.kind)
        assertEquals(S3Flavor.AWS, aws.flavor)
        assertEquals(3L, aws.gen)
        assertEquals(CreateOnly.AUTO, aws.createOnly)
        assertEquals(S3Style.VIRTUAL, aws.s3?.style)
        assertEquals("example-bucket", aws.s3?.bucket)
        assertEquals(true, aws.s3?.keyIdSet)
        assertEquals("opensensor", aws.prefix)
        assertEquals("", aws.endpoint)
        assertTrue(aws.hasTarget)

        val sc = UploadTarget.parse(
            """{"up":{"on":0,"kind":"sourcecoop","complete":1,"draft":0,"gen":1,"create_only":"auto","ca_set":0,"ca_sha256":"",""" +
                """"sc":{"account":"example","product":"intake","service_account":"example--board","key_set":1}}}""",
        )
        assertEquals(UploadKind.SOURCE_COOP, sc.kind)
        assertEquals("example--board", sc.sourceCoop?.serviceAccount)
        assertEquals(true, sc.sourceCoop?.keySet)
        assertNull(sc.s3)

        val az = UploadTarget.parse(
            """{"up":{"on":1,"kind":"azure_sas","complete":1,"draft":0,"gen":2,"create_only":"auto","ca_set":0,"ca_sha256":"",""" +
                """"az":{"account":"exampleacct","container":"things","sas_set":1,"se":1829174400}}}""",
        )
        assertEquals(1829174400L, az.azure?.sasExpiry)
        assertTrue(az.azure!!.sasExpiryReported)
        assertEquals(true, az.azure?.sasSet)
    }

    @Test
    fun `a gcs page 8 keeps the path style and the aws field order`() {
        val gcs = UploadTarget.parse(
            """{"up":{"on":0,"kind":"s3","complete":1,"draft":0,"gen":4,"create_only":"auto","ca_set":0,"ca_sha256":"",""" +
                """"s3":{"flavor":"gcs","region":"auto","bucket":"example-things","style":"path","http_lan":0,"key_id_set":1,"secret_set":1}}}""",
            page9 = """{"up":{"endpoint":""}}""",
        )
        assertEquals(S3Flavor.GCS, gcs.flavor)
        assertEquals(S3Style.PATH, gcs.s3?.style)
        assertEquals("auto", gcs.s3?.region)
        assertEquals("example-things", gcs.s3?.bucket)
        assertEquals(false, gcs.s3?.httpLan)
        assertEquals(true, gcs.s3?.secretSet)
        assertTrue(gcs.hasTarget)
        assertEquals(S3Flavor.GCS, UploadDraft.of(gcs)?.flavor)
    }

    @Test
    fun `a stored bucket reads back by the rule of its flavour`() {
        fun bucket(flavor: String, name: String) = UploadTarget.parse(
            """{"up":{"on":0,"kind":"s3","complete":1,"draft":0,"gen":1,"create_only":"auto","ca_set":0,"ca_sha256":"",""" +
                """"s3":{"flavor":"$flavor","region":"us-east-1","bucket":"$name","style":"path","http_lan":0,"key_id_set":1,"secret_set":1}}}""",
        ).s3?.bucket
        // Not a whole IPv4 literal, so the board takes them, and the phone reads them back.
        assertEquals("999.999.999.999", bucket("generic", "999.999.999.999"))
        assertEquals("010.0.0.1", bucket("aws", "010.0.0.1"))
        // A name only another flavour keeps for itself reads back too.
        assertEquals("google-things", bucket("generic", "google-things"))
        assertEquals("things-s3alias", bucket("gcs", "things-s3alias"))
        assertNull(bucket("aws", "10.0.0.1"))
        assertNull(bucket("gcs", "google-things"))
    }

    @Test
    fun `no committed target reads as no target`() {
        val none = UploadTarget.parse("""{"up":{"on":0,"kind":null,"complete":0,"draft":0,"gen":0,"create_only":"auto","ca_set":0,"ca_sha256":""}}""")
        assertFalse(none.hasTarget)
        assertNull(none.kind)
        assertEquals(false, none.complete)
        assertNull(UploadDraft.of(none))
    }

    @Test
    fun `an absent page or field stays null never a default`() {
        val empty = UploadTarget.parse("{}")
        assertNull(empty.on)
        assertNull(empty.kind)
        assertNull(empty.createOnly)
        assertNull(empty.endpoint)
        assertNull(empty.publicEndpoint)
        assertFalse(UploadTarget.offered("{}"))
        assertFalse(UploadTarget.offered("not json"))
        assertTrue(UploadTarget.offered(awsPage8))

        val partial = UploadTarget.parse("""{"up":{"kind":"s3","s3":{"flavor":"generic"}}}""")
        assertEquals(UploadKind.S3, partial.kind)
        assertNull(partial.on)
        assertNull(partial.s3?.region)
        assertNull(partial.s3?.keyIdSet)
        assertNull(partial.prefix)
    }

    @Test
    fun `an azure SAS without se is a stored policy not an unknown expiry`() {
        val policy = UploadTarget.parse("""{"up":{"kind":"azure_sas","az":{"sas_set":1,"se":null}}}""")
        assertNull(policy.azure?.sasExpiry)
        assertTrue(policy.azure!!.sasExpiryReported)
        val silent = UploadTarget.parse("""{"up":{"kind":"azure_sas","az":{"sas_set":1}}}""")
        assertFalse(silent.azure!!.sasExpiryReported)
    }

    @Test
    fun `unknown words read as null and keep an unknown kind visible`() {
        val t = UploadTarget.parse("""{"up":{"kind":"ftp","create_only":"maybe","on":2,"s3":{"flavor":"aws"}}}""")
        assertNull(t.kind)
        assertEquals("ftp", t.kindText)
        assertTrue(t.hasTarget)
        assertNull(t.createOnly)
        assertNull(t.on)
        assertNull(t.s3)
        assertNull(UploadDraft.of(t))

        val s3 = UploadTarget.parse("""{"up":{"kind":"s3","s3":{"flavor":"oss","style":"dns","http_lan":"1"}}}""")
        assertNull(s3.s3?.flavor)
        assertNull(s3.s3?.style)
        assertNull(s3.s3?.httpLan)
    }

    @Test
    fun `a kind object of another kind is ignored`() {
        val t = UploadTarget.parse("""{"up":{"kind":"s3","sc":{"account":"example","key_set":1}}}""")
        assertNull(t.sourceCoop)
    }

    @Test
    fun `values over the contract limits read as null never trimmed`() {
        val long = "a".repeat(129)
        val t = UploadTarget.parse(
            """{"up":{"kind":"s3","gen":4294967296,"ca_sha256":"XYZ","s3":{"region":"${"r".repeat(33)}","bucket":"Bad_Bucket"}}}""",
            page9 = """{"up":{"endpoint":"https://${"h".repeat(130)}"}}""",
            page10 = """{"up":{"prefix":"$long","source_url":"http://example.org"}}""",
            page12 = """{"up":{"host_name":"${"n".repeat(65)}","host_url":"https://example.org"}}""",
        )
        assertNull(t.gen)
        assertNull(t.caSha256)
        assertNull(t.s3?.region)
        assertNull(t.s3?.bucket)
        assertNull(t.endpoint)
        assertNull(t.prefix)
        assertNull(t.sourceUrl)
        assertNull(t.hostName)
        assertEquals("https://example.org", t.hostUrl)
        assertEquals(UInt.MAX_VALUE.toLong(), UploadTarget.parse("""{"up":{"gen":4294967295}}""").gen)
    }

    @Test
    fun `the status page parses with its test`() {
        val s = UploadStatus.parse(
            """{"up":{"state":"uploading","collection":"ok","err":null,"code":"","http":201,"retry_s":null,""" +
                """"queued":12,"done":40,"kib":610,"last_ok":1797465600,"last_err":null,""" +
                """"test":{"state":"done","result":"ok","create_only":"honoured","overwrite":"ok","err":null,"code":"","http":200,"at":1797465000}}}""",
        )
        assertEquals(UploadState.UPLOADING, s.state)
        assertEquals(CollectionState.OK, s.collection)
        assertNull(s.err)
        assertEquals(201, s.http)
        assertEquals(12L, s.queued)
        assertEquals(1797465600L, s.lastOk)
        assertNull(s.lastErr)
        assertEquals(UploadTestState.DONE, s.test?.state)
        assertEquals(UploadTestResult.OK, s.test?.result)
        assertEquals(CreateOnlyOutcome.HONOURED, s.test?.createOnly)
        assertEquals(OverwriteOutcome.OK, s.test?.overwrite)
        assertEquals(1797465000L, s.test?.at)
    }

    @Test
    fun `a stopped status carries its error class and code`() {
        val s = UploadStatus.parse("""{"up":{"state":"stopped","err":"auth","code":"AccessDenied","http":403,"test":{"state":"done","result":"failed","create_only":"rejected","overwrite":"untested","err":"rejected"}}}""")
        assertEquals(UploadState.STOPPED, s.state)
        assertEquals(UploadError.AUTH, s.err)
        assertTrue(s.err!!.stops)
        assertEquals("AccessDenied", s.code)
        assertEquals(CreateOnlyOutcome.REJECTED, s.test?.createOnly)
        assertEquals(OverwriteOutcome.UNTESTED, s.test?.overwrite)
        assertEquals(UploadError.REJECTED, s.test?.err)
    }

    @Test
    fun `status values out of range or unknown read as null`() {
        val s = UploadStatus.parse(
            """{"up":{"state":"sleeping","collection":"maybe","err":"cosmic","code":"${"A".repeat(41)}","retry_s":3601,"queued":-1,"done":"40","kib":4294967296,"test":{"state":"later","result":"meh"}}}""",
        )
        assertNull(s.state)
        assertNull(s.collection)
        assertNull(s.err)
        assertNull(s.code)
        assertNull(s.retrySeconds)
        assertNull(s.queued)
        assertNull(s.done)
        assertNull(s.kib)
        assertNull(s.test?.state)
        assertNull(s.test?.result)
        assertEquals(3600, UploadStatus.parse("""{"up":{"retry_s":3600}}""").retrySeconds)
        assertNull(UploadStatus.parse("""{"up":{"code":"bad code"}}""").code)
        assertNull(UploadStatus.parse("{}").state)
    }

    @Test
    fun `taken counts the names the store already holds`() {
        assertEquals(3L, UploadStatus.parse("""{"up":{"state":"idle","queued":0,"done":40,"taken":3}}""").taken)
        assertEquals(0L, UploadStatus.parse("""{"up":{"taken":0}}""").taken)
        assertNull(UploadStatus.parse("""{"up":{"taken":null}}""").taken, "before the first count")
        for (bad in listOf("-1", "4294967296", "\"3\"", "true", "1.5")) assertNull(UploadStatus.parse("""{"up":{"taken":$bad}}""").taken, bad)
    }

    /** Firmware v0.1.0 sends no `refused`, and the app works without it. */
    @Test
    fun `refused counts the files the store never takes`() {
        assertEquals(2L, UploadStatus.parse("""{"up":{"state":"idle","taken":3,"refused":2}}""").refused)
        assertEquals(0L, UploadStatus.parse("""{"up":{"refused":0}}""").refused)
        for (none in listOf("""{"up":{"state":"idle","taken":3}}""", """{"up":{"refused":null}}""", """{"up":{"refused":-1}}""", """{"up":{"refused":"2"}}""")) assertNull(UploadStatus.parse(none).refused, none)
    }

    /** Firmware up to v0.2.0 never sends `wait_until`, and a problem always goes first. */
    @Test
    fun `wait until is the time that files wait for and never stands beside a problem`() {
        fun until(state: String, err: String, wait: String, queued: String = "4") =
            UploadStatus.parse("""{"up":{"state":"$state","err":$err,"http":429,"queued":$queued,"wait_until":$wait,"done":40}}""").waitUntil
        for (state in listOf("idle", "uploading")) {
            assertEquals(1793232000L, until(state, "null", "1793232000"), state)
            assertNull(until(state, "null", "1793232000", queued = "0"), "$state, no file is left")
            assertEquals(1793232000L, until(state, "null", "1793232000", queued = "null"), "$state, not counted yet")
            for (err in listOf("\"throttled\"", "\"cosmic\"")) assertNull(until(state, err, "1793232000"), "$state $err")
            for (bad in listOf("null", "0", "-1", "4294967296", "\"1793232000\"", "true", "1.5")) assertNull(until(state, "null", bad), "$state $bad")
        }
        for (state in listOf("off", "backoff", "stopped", "wait_network", "sleeping")) assertNull(until(state, "null", "1793232000"), state)
        assertNull(UploadStatus.parse("""{"up":{"state":"idle","err":null,"queued":4}}""").waitUntil)
    }
}
