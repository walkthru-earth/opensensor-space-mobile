package space.opensensor.stac

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadRules
import space.opensensor.data.protocol.UploadTarget

/**
 * Where a Thing Collection says its files are. [globScheme] and [location] make the start of
 * `partition:glob`, `<globScheme>://<location>/thing=<uuid>/...`, and [upload] is the
 * `storage:schemes.upload` entry, null when the Collection names no storage and lists no Storage
 * extension.
 */
data class CollectionStorage(val globScheme: String, val location: String, val upload: JsonObject? = null) {
    companion object {
        /** The Storage extension a Collection lists when it has an [upload] scheme. */
        const val EXTENSION = "https://stac-extensions.github.io/storage/v2.0.0/schema.json"

        /**
         * What the board writes in its Collection for the committed [target], as firmware
         * `upload::glob_location` and `upload::storage_fields` build it for the Root tree the board
         * uploads to (firmware decision 0006 and `ble-sync-protocol.md`, "Endpoint, style and platform").
         *
         * `s3` `aws` and `generic` give `s3://<bucket>[/<prefix>]`, `gcs` gives `gs://<bucket>[/<prefix>]`
         * with no scheme, `sourcecoop` gives `s3://<account>/<product>[/<prefix>]` and `azure_sas` gives
         * `az://<container>[/<prefix>]`. Null when the board did not report a value the result needs, or
         * holds a kind this app does not know, so the phone never names a storage the board would not.
         */
        fun of(target: UploadTarget): CollectionStorage? {
            val prefix = target.prefix ?: return null
            return when (target.kind ?: return null) {
                UploadKind.S3 -> s3Target(target, prefix)
                UploadKind.SOURCE_COOP -> {
                    val sc = target.sourceCoop ?: return null
                    val account = sc.account.orNull() ?: return null
                    val product = sc.product.orNull() ?: return null
                    CollectionStorage(
                        "s3",
                        location(account, if (prefix.isEmpty()) product else "$product/$prefix"),
                        sourceCoopScheme(account),
                    )
                }
                UploadKind.AZURE_SAS -> {
                    val az = target.azure ?: return null
                    val account = az.account.orNull() ?: return null
                    val container = az.container.orNull() ?: return null
                    CollectionStorage(
                        "az",
                        location(container, prefix),
                        scheme("ms-azure", AZURE_PLATFORM, account = account, container = container, title = "Azure Blob Storage"),
                    )
                }
            }
        }

        /**
         * The https address at which people read the `collection.json` of [thing] at [target], in the form the registry takes
         * (`schema/entry.schema.json` of walkthru-earth/opensensor-registry). It follows from the stored target alone, so nobody
         * has checked that it opens without a key. Null when the target names no such address. That is a store without TLS, one
         * this app cannot describe ([of]), a bucket name with a dot as part of the host, which no certificate covers, and Cloudflare R2
         * without a public address, whose upload address never answers without a key.
         */
        fun address(target: UploadTarget, thing: String): String? {
            val storage = of(target) ?: return null
            val files = storage.location
            val upload = storage.upload ?: return "$GCS_PLATFORM/$files/${collectionOf(thing)}"
            fun member(key: String) = (upload[key] as? JsonPrimitive)?.content.orEmpty()
            val platform = member("platform")
            if (!platform.startsWith("https://") || platform.endsWith(R2_HOST)) return null
            val bucket = member("bucket")
            val base = if ("{bucket}" in platform) {
                if ('.' in bucket) return null
                platform.replace("{bucket}", bucket).replace("{region}", member("region")) + files.removePrefix(bucket)
            } else {
                platform.replace("{account}", member("account")) + "/$files"
            }
            return "$base/${collectionOf(thing)}"
        }

        private fun collectionOf(thing: String) = "thing=$thing/collection.json"

        private fun s3Target(target: UploadTarget, prefix: String): CollectionStorage? {
            val s3 = target.s3 ?: return null
            val bucket = s3.bucket.orNull() ?: return null
            return when (s3.flavor ?: return null) {
                // GCS has no Storage scheme, so the Collection lists no Storage extension.
                S3Flavor.GCS -> CollectionStorage("gs", location(bucket, prefix))
                S3Flavor.AWS -> {
                    // An empty up.s3.region means us-east-1, as the board resolves it.
                    val region = (s3.region ?: return null).ifEmpty { AWS_DEFAULT_REGION }
                    CollectionStorage("s3", location(bucket, prefix), scheme("aws-s3", AWS_PLATFORM, bucket = bucket, region = region, title = "Amazon S3"))
                }
                S3Flavor.GENERIC -> {
                    val endpoint = target.endpoint.orNull() ?: return null
                    val style = s3.style ?: return null
                    // People read at the public endpoint when there is one, always in path style.
                    val platform = target.publicEndpoint.orNull() ?: genericPlatform(endpoint, style) ?: return null
                    // A generic store names its region only when the owner set one.
                    val region = s3.region ?: return null
                    // At source.coop the entry is the one of a `sourcecoop` target, whatever region signs the upload.
                    if (target.publicEndpoint == UploadRules.SOURCE_COOP_URL) return CollectionStorage("s3", location(bucket, prefix), sourceCoopScheme(bucket))
                    CollectionStorage(
                        "s3",
                        location(bucket, prefix),
                        scheme("custom-s3", platform, bucket = bucket, region = region, title = "S3 compatible object storage"),
                    )
                }
            }
        }

        /**
         * `<scheme>://[{bucket}.]<host>[:port]`, the endpoint with no path, as `upload::storage_platform`
         * writes it. Firmware `parse_endpoint` stores `:443` on `https` and `:80` on `http` as no port, so
         * the default port is left out.
         */
        private fun genericPlatform(endpoint: String, style: S3Style): String? {
            val scheme = endpoint.substringBefore("://", missingDelimiterValue = "")
            if (scheme != "https" && scheme != "http") return null
            val authority = endpoint.substringAfter("://").substringBefore('/')
            val host = authority.substringBefore(':')
            if (host.isEmpty()) return null
            val port = authority.substringAfter(':', missingDelimiterValue = "")
            val defaultPort = (scheme == "https" && port == "443") || (scheme == "http" && port == "80")
            val hostPort = if (port.isEmpty() || defaultPort) host else "$host:$port"
            return "$scheme://" + (if (style == S3Style.VIRTUAL) "{bucket}." else "") + hostPort
        }

        private fun sourceCoopScheme(account: String) =
            scheme("custom-s3", UploadRules.SOURCE_COOP_URL, bucket = account, region = SOURCE_COOP_REGION, title = "Source Cooperative")

        /** The bucket or container, then the key root when it is not empty, with no empty segment. */
        private fun location(bucket: String, root: String) = if (root.isEmpty()) bucket else "$bucket/$root"

        /** The `storage:schemes.upload` members in the firmware order, each left out when empty. */
        private fun scheme(
            type: String,
            platform: String,
            bucket: String = "",
            region: String = "",
            account: String = "",
            container: String = "",
            title: String,
        ): JsonObject = buildJsonObject {
            put("type", type)
            put("platform", platform)
            listOf("bucket" to bucket, "region" to region, "account" to account, "container" to container, "title" to title)
                .filter { it.second.isNotEmpty() }
                .forEach { (key, value) -> put(key, value) }
        }

        private fun String?.orNull(): String? = this?.takeIf { it.isNotEmpty() }

        private const val AWS_DEFAULT_REGION = "us-east-1"
        private const val AWS_PLATFORM = "https://{bucket}.s3.{region}.amazonaws.com"
        private const val GCS_PLATFORM = "https://storage.googleapis.com"
        private const val R2_HOST = ".r2.cloudflarestorage.com"
        private const val SOURCE_COOP_REGION = "us-west-2"
        private const val AZURE_PLATFORM = "https://{account}.blob.core.windows.net"
    }
}
