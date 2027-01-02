package space.opensensor.stac

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import space.opensensor.data.protocol.AzureTarget
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.SourceCoopTarget
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One upload target of each kind and what the board's Collection says for it. [glob] is the start of
 * `partition:glob` before `/thing=` and [schemes] the `storage:schemes` JSON, null for none. Each
 * [name] is an entry of firmware `tools/fixtures/stac/collection_cases.json` (stac-opensensor dbcc4a41),
 * whose `target` holds these values. `FirmwareCollectionStorageTest` compares them with that file.
 */
internal object FirmwareStorageCases {
    data class Case(val name: String, val target: UploadTarget, val glob: String, val schemes: String?)

    private fun s3(flavor: S3Flavor, bucket: String, region: String, style: S3Style = S3Style.PATH, endpoint: String = "", prefix: String = "") =
        UploadTarget(kind = UploadKind.S3, s3 = S3Target(flavor = flavor, region = region, bucket = bucket, style = style), endpoint = endpoint, prefix = prefix)

    private fun sourceCoop(account: String, product: String, prefix: String = "") =
        UploadTarget(kind = UploadKind.SOURCE_COOP, sourceCoop = SourceCoopTarget(account = account, product = product), endpoint = "", prefix = prefix)

    private fun azure(account: String, container: String, prefix: String = "") =
        UploadTarget(kind = UploadKind.AZURE_SAS, azure = AzureTarget(account = account, container = container), endpoint = "", prefix = prefix)

    private const val AWS = """"type":"aws-s3","platform":"https://{bucket}.s3.{region}.amazonaws.com""""
    private const val COOP = """{"upload":{"type":"custom-s3","platform":"https://data.source.coop","bucket":"walkthru-earth","region":"us-west-2","title":"Source Cooperative"}}"""
    private const val AZURE =
        """{"upload":{"type":"ms-azure","platform":"https://{account}.blob.core.windows.net","account":"ridgeairdata","container":"opensensor","title":"Azure Blob Storage"}}"""

    val cases = listOf(
        Case(
            "s3 aws",
            s3(S3Flavor.AWS, "osu-air", "af-south-1"),
            "s3://osu-air",
            """{"upload":{$AWS,"bucket":"osu-air","region":"af-south-1","title":"Amazon S3"}}""",
        ),
        Case(
            "waveshare",
            s3(S3Flavor.AWS, "cairo-bike-sensor", "eu-central-1", style = S3Style.VIRTUAL, prefix = "opensensor"),
            "s3://cairo-bike-sensor/opensensor",
            """{"upload":{$AWS,"bucket":"cairo-bike-sensor","region":"eu-central-1","title":"Amazon S3"}}""",
        ),
        Case(
            "s3 generic with region",
            s3(S3Flavor.GENERIC, "cairo-bike", "us-east-1", endpoint = "https://minio.example.org:9000", prefix = "opensensor/things"),
            "s3://cairo-bike/opensensor/things",
            """{"upload":{"type":"custom-s3","platform":"https://minio.example.org:9000","bucket":"cairo-bike","region":"us-east-1","title":"S3 compatible object storage"}}""",
        ),
        // A virtual style target with a dotted bucket, which the board refuses to commit (firmware
        // `validate_target`, `BadStyle`). The case mirrors canonical.mjs, where only its output matters.
        Case(
            "s3 generic bucket host",
            s3(S3Flavor.GENERIC, "cairo.bike", "", style = S3Style.VIRTUAL, endpoint = "http://objects.example.net"),
            "s3://cairo.bike",
            """{"upload":{"type":"custom-s3","platform":"http://{bucket}.objects.example.net","bucket":"cairo.bike","title":"S3 compatible object storage"}}""",
        ),
        Case("s3 gcs", s3(S3Flavor.GCS, "ridge-air", "", prefix = "air"), "gs://ridge-air/air", null),
        Case("cores3", sourceCoop("walkthru-earth", "opensensor-space"), "s3://walkthru-earth/opensensor-space", COOP),
        Case("sourcecoop with prefix", sourceCoop("walkthru-earth", "opensensor-space", "ghana/2026"), "s3://walkthru-earth/opensensor-space/ghana/2026", COOP),
        Case("crowpanel", azure("ridgeairdata", "opensensor"), "az://opensensor", AZURE),
        Case("azure with prefix", azure("ridgeairdata", "opensensor", "v1/air"), "az://opensensor/v1/air", AZURE),
    )

    fun schemesOf(storage: CollectionStorage): JsonObject? = storage.upload?.let { JsonObject(mapOf("upload" to it)) }

    fun parse(schemes: String?): JsonObject? = schemes?.let { Json.parseToJsonElement(it).jsonObject }
}

class CollectionStorageTest {
    @Test
    fun eachTargetKindGivesTheGlobAndSchemesTheBoardWrites() {
        FirmwareStorageCases.cases.forEach { case ->
            val storage = CollectionStorage.of(case.target)
            requireNotNull(storage) { "${case.name} gave no storage" }
            assertEquals(case.glob, "${storage.globScheme}://${storage.location}", case.name)
            assertEquals(FirmwareStorageCases.parse(case.schemes), FirmwareStorageCases.schemesOf(storage), case.name)
        }
    }

    @Test
    fun aGenericPlatformLeavesOutTheDefaultPort() {
        // Firmware `parse_endpoint` stores https :443 and http :80 as no port, and `storage_platform`
        // writes a port only when there is one. `hosted` and `kMinioTarget` in `tools/test_upload.cpp`.
        fun platform(endpoint: String, style: S3Style) = CollectionStorage.of(
            UploadTarget(
                kind = UploadKind.S3,
                s3 = S3Target(flavor = S3Flavor.GENERIC, region = "", bucket = "opensensor", style = style),
                endpoint = endpoint,
                prefix = "",
            ),
        )?.upload?.get("platform")?.jsonPrimitive?.content
        assertEquals("https://{bucket}.fsn1.your-objectstorage.com", platform("https://fsn1.your-objectstorage.com:443", S3Style.VIRTUAL))
        assertEquals("http://192.168.1.20", platform("http://192.168.1.20:80", S3Style.PATH))
        assertEquals("http://192.168.1.20:9000", platform("http://192.168.1.20:9000", S3Style.PATH))
        assertEquals("http://192.168.1.20:443", platform("http://192.168.1.20:443", S3Style.PATH))
        assertEquals("https://minio.example.org:80", platform("https://minio.example.org:80", S3Style.PATH))
    }

    /** What the registry takes in `collection` (`schema/entry.schema.json` of walkthru-earth/opensensor-registry). */
    private val entry = Regex("""^https://[A-Za-z0-9.-]+(:[0-9]+)?/([^\s?#@\\<>"]+/)?collection\.json$""")

    @Test
    fun eachTargetPeopleCanReadHasTheAddressTheRegistryTakes() {
        val thing = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
        val address = FirmwareStorageCases.cases.associate { it.name to CollectionStorage.address(it.target, thing) }
        val file = "thing=$thing/collection.json"
        assertEquals(
            mapOf(
                "s3 aws" to "https://osu-air.s3.af-south-1.amazonaws.com/$file",
                "waveshare" to "https://cairo-bike-sensor.s3.eu-central-1.amazonaws.com/opensensor/$file",
                "s3 generic with region" to "https://minio.example.org:9000/cairo-bike/opensensor/things/$file",
                // No TLS.
                "s3 generic bucket host" to null,
                "s3 gcs" to "https://storage.googleapis.com/ridge-air/air/$file",
                "cores3" to "https://data.source.coop/walkthru-earth/opensensor-space/$file",
                "sourcecoop with prefix" to "https://data.source.coop/walkthru-earth/opensensor-space/ghana/2026/$file",
                "crowpanel" to "https://ridgeairdata.blob.core.windows.net/opensensor/$file",
                "azure with prefix" to "https://ridgeairdata.blob.core.windows.net/opensensor/v1/air/$file",
            ),
            address,
        )
        address.values.filterNotNull().forEach { assertTrue(entry.matches(it), it) }
    }

    @Test
    fun theAddressIsTheOnePeopleReadAt() {
        fun address(endpoint: String, public: String, bucket: String = "my-org", style: S3Style = S3Style.PATH) = CollectionStorage.address(
            UploadTarget(
                kind = UploadKind.S3,
                s3 = S3Target(flavor = S3Flavor.GENERIC, region = "", bucket = bucket, style = style),
                endpoint = endpoint,
                publicEndpoint = public,
                prefix = "air",
            ),
            "t",
        )
        assertEquals("https://read.example.org/my-org/air/thing=t/collection.json", address("https://upload.example.org", "https://read.example.org", style = S3Style.VIRTUAL))
        assertEquals("https://my-org.objects.example.org/air/thing=t/collection.json", address("https://objects.example.org", "", style = S3Style.VIRTUAL))
        assertNull(address("https://objects.example.org", "", bucket = "my.org", style = S3Style.VIRTUAL))
        // The upload address of R2 never answers without a key.
        assertNull(address("https://0123.r2.cloudflarestorage.com", ""))
        assertEquals("https://read.example.org/my-org/air/thing=t/collection.json", address("https://0123.r2.cloudflarestorage.com", "https://read.example.org"))
        assertNull(CollectionStorage.address(UploadTarget(), "t"))
    }

    /** The accepted generic targets of stac-opensensor `fixtures/upload-targets.json` with a public endpoint (770f0886). */
    @Test
    fun thePublicEndpointIsThePlatform() {
        fun target(json: String) = checkNotNull(OwnerTargets.uploadTarget(Json.parseToJsonElement(json).jsonObject))
        fun generic(endpoint: String, region: String, more: String) = target("""{"kind":"s3","flavor":"generic","bucket":"my-org","endpoint":"$endpoint","region":"$region",$more}""")
        fun scheme(platform: String, region: String, title: String = "S3 compatible object storage") =
            FirmwareStorageCases.parse("""{"upload":{"type":"custom-s3","platform":"$platform","bucket":"my-org","region":"$region","title":"$title"}}""")
        val coop = scheme("https://data.source.coop", "us-west-2", "Source Cooperative")
        val sourceCoop = target("""{"kind":"sourcecoop","account":"my-org","product":"air","prefix":"dev"}""")
        val public = """"prefix":"air/dev","public_endpoint":"https://data.source.coop""""
        for ((name, target, schemes) in listOf(
            Triple("a gateway", generic("https://upload.example.org", "us-west-2", public), coop),
            Triple("a signing region of its own", generic("https://upload.example.org", "auto", public), coop),
            Triple("the same place as a sourcecoop target", sourceCoop, coop),
            Triple("a port", generic("http://10.0.0.5:9000", "garage", """"prefix":"air/dev","public_endpoint":"https://s3.example.org:9443""""), scheme("https://s3.example.org:9443", "garage")),
            Triple("read path style", generic("https://{bucket}.upload.example.org", "us-east-1", """"prefix":"air/dev","public_endpoint":"https://read.example.org""""), scheme("https://read.example.org", "us-east-1")),
            Triple("none", generic("https://upload.example.org", "auto", """"prefix":"air/dev""""), scheme("https://upload.example.org", "auto")),
        )) {
            val storage = assertNotNull(CollectionStorage.of(target), name)
            assertEquals("s3://my-org/air/dev", "${storage.globScheme}://${storage.location}", name)
            assertEquals(schemes, FirmwareStorageCases.schemesOf(storage), name)
        }
    }

    @Test
    fun anAwsTargetWithNoRegionNamesTheDefaultRegion() {
        // Firmware tools/test_upload.cpp aws_default, an empty up.s3.region resolves to us-east-1.
        val target = UploadTarget(kind = UploadKind.S3, s3 = S3Target(flavor = S3Flavor.AWS, region = "", bucket = "opensensor-test"), prefix = "")
        assertEquals("us-east-1", CollectionStorage.of(target)?.upload?.get("region")?.jsonPrimitive?.content)
    }

    @Test
    fun aValueTheBoardDidNotReportGivesNoStorage() {
        val aws = UploadTarget(kind = UploadKind.S3, s3 = S3Target(flavor = S3Flavor.AWS, region = "eu-central-1", bucket = "b-1"), prefix = "")
        val generic = UploadTarget(
            kind = UploadKind.S3,
            s3 = S3Target(flavor = S3Flavor.GENERIC, region = "", bucket = "b-1", style = S3Style.PATH),
            endpoint = "https://minio.example.org",
            prefix = "",
        )
        val coop = UploadTarget(kind = UploadKind.SOURCE_COOP, sourceCoop = SourceCoopTarget(account = "a", product = "p"), prefix = "")
        val azure = UploadTarget(kind = UploadKind.AZURE_SAS, azure = AzureTarget(account = "acct", container = "c-1"), prefix = "")
        listOf(aws, generic, coop, azure).forEach { assertNotNull(CollectionStorage.of(it), it.toString()) }

        val silent = listOf(
            "no target" to UploadTarget(),
            "a kind this app does not know" to UploadTarget(kindText = "ftp", prefix = ""),
            "no prefix reported" to aws.copy(prefix = null),
            "no s3 object" to aws.copy(s3 = null),
            "no flavour" to aws.copy(s3 = aws.s3!!.copy(flavor = null)),
            "no bucket" to aws.copy(s3 = aws.s3!!.copy(bucket = "")),
            "aws region not reported" to aws.copy(s3 = aws.s3!!.copy(region = null)),
            "generic endpoint not reported" to generic.copy(endpoint = null),
            "generic endpoint empty" to generic.copy(endpoint = ""),
            "generic style not reported" to generic.copy(s3 = generic.s3!!.copy(style = null)),
            "generic region not reported" to generic.copy(s3 = generic.s3!!.copy(region = null)),
            "source.coop product empty" to coop.copy(sourceCoop = coop.sourceCoop!!.copy(product = "")),
            "source.coop account not reported" to coop.copy(sourceCoop = coop.sourceCoop!!.copy(account = null)),
            "azure container not reported" to azure.copy(azure = azure.azure!!.copy(container = null)),
            "azure account empty" to azure.copy(azure = azure.azure!!.copy(account = "")),
        )
        silent.forEach { (why, target) -> assertNull(CollectionStorage.of(target), why) }
    }
}
