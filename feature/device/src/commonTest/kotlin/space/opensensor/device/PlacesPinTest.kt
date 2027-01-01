package space.opensensor.device

import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The table "The places" in docs/desk.md of walkthru-earth/opensensor-registry at commit ff5f828, word for word. */
private const val PLACES = """
| | Production | Development |
| --- | --- | --- |
| The desk | `https://place.opensensor.space` | `https://place-dev.opensensor.space` |
| `up.kind` | `s3` | `s3` |
| `up.s3.flavor` | `generic` | `generic` |
| `up.endpoint` | `https://upload.opensensor.space` | `https://upload-dev.opensensor.space` |
| `up.s3.style` | `path` | `path` |
| `up.s3.region` | `us-west-2` | `us-west-2` |
| `up.s3.bucket` | `walkthru-earth` | `walkthru-earth` |
| `up.prefix` | `opensensor-space/dev` | `opensensor-space-dev/dev` |
| `up.public_endpoint` | `https://data.source.coop` | `https://data.source.coop` |
| `up.s3.key_id` | The UUID | The UUID |
| `up.host_name` | `Source Cooperative` | `Source Cooperative` |
| `up.host_url` | `https://source.coop/walkthru-earth/opensensor-space` | `https://source.coop/walkthru-earth/opensensor-space-dev` |
| `up.source_url` | `https://registry.opensensor.space/#<uuid>` | `https://github.com/walkthru-earth/opensensor-registry/blob/main/docs/environments.md` |
"""

/** The stores in the code are those of the registry. */
class PlacesPinTest {
    @Test
    fun eachStoreHasTheValuesOfTheRegistry() {
        val rows = PLACES.trim().lines().drop(2).map { line -> line.trim('|').split('|').map { it.trim().trim('`') } }
        for ((column, place) in HostedPlace.entries.withIndex()) {
            val thing = "123e4567-e89b-12d3-a456-426614174000"
            val draft = place.draft(thing)
            val ours = listOf(
                "The desk" to place.desk, "up.kind" to draft.kind.wire, "up.s3.flavor" to draft.flavor?.wire, "up.endpoint" to draft.endpoint, "up.s3.style" to draft.style.wire, "up.s3.region" to draft.region,
                "up.s3.bucket" to draft.bucket, "up.prefix" to draft.prefix, "up.public_endpoint" to draft.publicEndpoint, "up.s3.key_id" to "The UUID", "up.host_name" to draft.hostName, "up.host_url" to draft.hostUrl,
                "up.source_url" to draft.sourceUrl.replace(thing, "<uuid>"),
            )
            assertEquals(rows.map { it[0] to it[1 + column] }, ours)
            assertEquals("https://${place.gateway}", draft.endpoint)
        }
    }

    /** Also when somebody typed the values, by the host or by the product under which people read the files. */
    @Test
    fun aTargetSaysWhichStoreItIs() {
        for (place in HostedPlace.entries) {
            val draft = place.draft("123e4567-e89b-12d3-a456-426614174000")
            assertEquals(place, HostedPlace.of(draft))
            assertEquals(place, HostedPlace.of(draft.copy(prefix = "", bucket = "x", endpoint = "https://${place.gateway.uppercase()}:443/")))
            assertEquals(place, HostedPlace.of(draft.copy(endpoint = "https://another-name.example.org")))
            assertEquals(place, HostedPlace.of(UploadDraft(UploadKind.SOURCE_COOP, scAccount = "walkthru-earth", scProduct = place.product)))
            assertNull(HostedPlace.of(draft.copy(endpoint = "https://another-name.example.org", publicEndpoint = "")))
        }
        assertNull(HostedPlace.of(UploadDraft(UploadKind.SOURCE_COOP, scAccount = "another", scProduct = "opensensor-space")))
        assertNull(HostedPlace.of(UploadDraft(UploadKind.S3, endpoint = "https://s3.example.org", publicEndpoint = UploadRules.SOURCE_COOP_URL, bucket = "walkthru-earth", prefix = "another/dev", style = S3Style.PATH)))
    }
}
