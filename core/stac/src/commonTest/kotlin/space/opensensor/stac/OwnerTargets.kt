package space.opensensor.stac

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import space.opensensor.data.protocol.AzureTarget
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.SourceCoopTarget
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget

/**
 * The upload target a board reports for the `target` of a stac-opensensor `owner.json` (f7f251e1
 * `scripts/canonical.mjs` `targetOf`), so a test reaches the Collection storage through
 * [CollectionStorage.of], the path the app takes. A generic `endpoint` that starts `{bucket}.` is the
 * `virtual` style with that part dropped, as `up.s3.style` and `up.endpoint` hold it
 * (`ble-sync-protocol.md`, "Endpoint, style and platform"). A missing `region` or `prefix` is the
 * empty value the board reports for an unset key. Null for a kind or flavour the profile does not name.
 */
internal object OwnerTargets {
    private const val VIRTUAL_HOST = "{bucket}."

    fun uploadTarget(target: JsonObject): UploadTarget? {
        fun text(key: String): String = (target[key] as? JsonPrimitive)?.content.orEmpty()
        val prefix = text("prefix")
        return when (text("kind")) {
            "s3" -> {
                val flavor = S3Flavor.of(text("flavor")) ?: return null
                val endpoint = text("endpoint")
                val virtual = endpoint.substringAfter("://").startsWith(VIRTUAL_HOST)
                UploadTarget(
                    kind = UploadKind.S3,
                    s3 = S3Target(
                        flavor = flavor,
                        region = text("region"),
                        bucket = text("bucket"),
                        style = if (virtual) S3Style.VIRTUAL else S3Style.PATH,
                    ),
                    endpoint = if (virtual) endpoint.replaceFirst("://$VIRTUAL_HOST", "://") else endpoint,
                    publicEndpoint = text("public_endpoint"),
                    prefix = prefix,
                )
            }
            "sourcecoop" -> UploadTarget(
                kind = UploadKind.SOURCE_COOP,
                sourceCoop = SourceCoopTarget(account = text("account"), product = text("product")),
                endpoint = "",
                prefix = prefix,
            )
            "azure_sas" -> UploadTarget(
                kind = UploadKind.AZURE_SAS,
                azure = AzureTarget(account = text("account"), container = text("container")),
                endpoint = "",
                prefix = prefix,
            )
            else -> null
        }
    }

    /** The storage the board names for the `target` of [owner], an `owner.json` object. */
    fun storage(owner: JsonObject): CollectionStorage? = (owner["target"] as? JsonObject)?.let(::uploadTarget)?.let(CollectionStorage::of)
}
