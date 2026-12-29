package space.opensensor.data.protocol

import space.opensensor.model.SiteField
import space.opensensor.model.SiteRules
import kotlin.io.encoding.Base64

/** Why an upload value is refused before it is sent. Each one mirrors a firmware `ERROR` 12. */
enum class UploadProblem {
    /** The commit needs this value and it is empty. */
    REQUIRED,

    /** Too few or too many bytes. */
    LENGTH,

    /** A character the key does not allow. */
    CHARSET,

    /** An access key ID with `/` or `,`, which break the SigV4 `Authorization` header. */
    KEY_ID_SEPARATOR,

    /** The value breaks the key's shape, such as a `-` at an end, `..` or an empty prefix segment. */
    FORMAT,

    /** A bucket name the provider keeps for itself, an `xn--` or `-s3alias` name on AWS or a `goog` name on GCS. */
    BUCKET_RESERVED,

    /** A link that is not `https://`, or an endpoint that is neither `https://` nor `http://`. */
    SCHEME,

    /** An `http://` endpoint whose host is not an IPv4 literal in 10/8, 172.16/12 or 192.168/16. */
    HTTP_NOT_PRIVATE,

    /** Virtual host style for a bucket with a `.` or an IPv4 endpoint. */
    VIRTUAL_REFUSED,

    /** An `sck_` key whose checksum does not match. */
    CHECKSUM,

    /** A SAS that is not a container SAS with `sv`, `sig` and `sr=c`, or is an account or user delegation SAS. */
    SAS_SCOPE,

    /** A SAS `sp` other than the letters `a`, `c` and `w` in that order with `w` among them. */
    SAS_PERMISSIONS,

    /** A SAS `se` that does not parse, or has passed. */
    SAS_EXPIRY,

    /** A SAS with no `si` while `sp` or `se` is absent. */
    SAS_POLICY,

    /** A SAS `spr` other than `https`. */
    SAS_PROTOCOL,

    /** A CA that is not one or two PEM `CERTIFICATE` blocks. */
    CA_FORMAT,

    /** A public endpoint for a board whose page 9 has no such member. Such firmware refuses the key. */
    NEEDS_UPDATE,
}

/**
 * The value rules of the `up.` keys in the firmware "Upload target" Keys table, mirrored so the phone
 * refuses a value the board would refuse. Each check returns null when the value passes. Byte counts
 * are UTF-8. Nothing is trimmed, a stray space is refused like any other character.
 */
object UploadRules {
    const val PREFIX_MAX = 128
    const val ENDPOINT_MAX = 128
    const val PUBLIC_ENDPOINT_MAX = 96
    const val LINK_MAX = 96
    const val HOST_NAME_MAX = 64
    const val REGION_MAX = 32
    const val KEY_ID_MIN = 3
    const val KEY_ID_MAX = 128
    const val SECRET_MIN = 8
    const val SECRET_MAX = 128
    const val SC_KEY_BYTES = 40
    const val SAS_MAX = 512
    const val CA_PEM_MAX = 4096
    const val CA_BASE64_MAX = 5464

    /** The longest value part of one `up.ca` or `up.az.sas` line, continued with `.add`. */
    const val PART_MAX = 256

    /** The address people read source.coop at. The first segment of a key there is the product. */
    const val SOURCE_COOP_URL = "https://data.source.coop"

    private const val SC_KEY_PREFIX = "sck_"
    private const val BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private const val SAS_CHARS = "%&=._~+/:-"
    private const val SEGMENT_MARKS = "._-"

    /** `up.prefix`, empty or segments joined by single `/`, each a letter or digit then letters, digits, `.`, `_` or `-`. */
    fun prefix(value: String): UploadProblem? {
        if (value.encodeToByteArray().size > PREFIX_MAX) return UploadProblem.LENGTH
        if (value.isEmpty()) return null
        if (!value.all { asciiAlnum(it) || it in SEGMENT_MARKS || it == '/' }) return UploadProblem.CHARSET
        return if (value.split('/').all { it.isNotEmpty() && asciiAlnum(it[0]) }) null else UploadProblem.FORMAT
    }

    /**
     * `up.endpoint`, `https://` or `http://`, a lower case host or an IPv4 literal, an optional port
     * 1 to 65535 without a leading zero, nothing after. A host of only digits and dots must be a whole
     * IPv4 literal, so `10.1`, `256.1.1.1` and `01.1.1.1` are refused, as firmware `parse_endpoint`
     * refuses them. Empty passes, the commit check asks for it on `generic`.
     */
    fun endpoint(value: String): UploadProblem? {
        if (value.encodeToByteArray().size > ENDPOINT_MAX) return UploadProblem.LENGTH
        if (value.isEmpty()) return null
        val parts = endpointParts(value) ?: return UploadProblem.SCHEME
        val (_, host, port) = parts
        if (port != null) {
            if (port.isEmpty() || port.length > 5 || !port.all { it in '0'..'9' } || port[0] == '0') return UploadProblem.FORMAT
            if (port.toInt() !in 1..65535) return UploadProblem.FORMAT
        }
        if (host.isEmpty()) return UploadProblem.FORMAT
        if (!host.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) return UploadProblem.CHARSET
        if (host.all { it in '0'..'9' || it == '.' }) return if (isIpv4(host)) null else UploadProblem.FORMAT
        return if (host.split('.').all(::isLabel)) null else UploadProblem.FORMAT
    }

    /**
     * `up.public_endpoint`, stricter than [endpoint] as firmware `public_endpoint_ok` is. `https://` only, a
     * lower case DNS name of two or more labels whose last one starts with a letter, so no IP address, and an
     * optional port that is never 443. Empty passes and means that people read at the endpoint.
     */
    fun publicEndpoint(value: String): UploadProblem? {
        if (value.encodeToByteArray().size > PUBLIC_ENDPOINT_MAX) return UploadProblem.LENGTH
        if (value.isEmpty()) return null
        endpoint(value)?.let { return it }
        val (scheme, host, port) = endpointParts(value) ?: return UploadProblem.SCHEME
        if (scheme != "https") return UploadProblem.SCHEME
        return if (port == "443" || '.' !in host || host.substringAfterLast('.')[0] !in 'a'..'z') UploadProblem.FORMAT else null
    }

    /**
     * Whether people read a generic target at source.coop, by its [publicEndpoint] or by its [endpoint] when
     * it has none (firmware `reads_at_source_coop`). The prefix must not be empty there.
     */
    fun readsAtSourceCoop(publicEndpoint: String, endpoint: String): Boolean =
        publicEndpoint.ifEmpty { endpoint.removeSuffix(":443") } == SOURCE_COOP_URL

    /**
     * Whether an endpoint is allowed with [httpLan]. `http://` needs [httpLan] and an IPv4 literal in
     * a private range. An `https://` endpoint passes either way.
     */
    fun endpointScheme(value: String, httpLan: Boolean): UploadProblem? {
        val (scheme, host, _) = endpointParts(value) ?: return UploadProblem.SCHEME
        if (scheme == "https") return null
        return if (httpLan && isPrivateIpv4(host)) null else UploadProblem.HTTP_NOT_PRIVATE
    }

    /** Whether [value] is an `http://` endpoint to a private IPv4 literal, the only case `up.s3.http_lan` is offered. */
    fun isPrivateHttp(value: String): Boolean = endpointParts(value)?.let { it.first == "http" && isPrivateIpv4(it.second) } == true

    /** Whether the endpoint host is an IPv4 literal, where virtual host style is refused. */
    fun endpointIsIpv4(value: String): Boolean = endpointParts(value)?.let { isIpv4(it.second) } == true

    /** `up.s3.region`, 1 to 32 bytes of `[a-z0-9-]`. */
    fun region(value: String): UploadProblem? = when {
        value.isEmpty() || value.length > REGION_MAX -> UploadProblem.LENGTH
        !value.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } -> UploadProblem.CHARSET
        else -> null
    }

    /**
     * `up.s3.bucket` for [flavor], firmware `s3_bucket_ok`. 3 to 63 bytes of `[a-z0-9.-]`, a letter or
     * digit at each end, no `..`, not an IPv4 literal (four octets 0 to 255 without a leading zero, so
     * `999.999.999.999` passes as the board takes it). AWS also refuses its reserved prefixes and
     * suffixes, GCS a name that starts with `goog` or holds `google`.
     */
    fun bucket(value: String, flavor: S3Flavor): UploadProblem? = when {
        value.length !in 3..63 -> UploadProblem.LENGTH
        !value.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' } -> UploadProblem.CHARSET
        !lowerAlnum(value.first()) || !lowerAlnum(value.last()) || ".." in value || isIpv4(value) -> UploadProblem.FORMAT
        flavor == S3Flavor.AWS && (AWS_BUCKET_PREFIXES.any(value::startsWith) || AWS_BUCKET_SUFFIXES.any(value::endsWith)) -> UploadProblem.BUCKET_RESERVED
        flavor == S3Flavor.GCS && (value.startsWith("goog") || "google" in value) -> UploadProblem.BUCKET_RESERVED
        else -> null
    }

    private val AWS_BUCKET_PREFIXES = listOf("xn--", "sthree-", "amzn-s3-demo-")
    private val AWS_BUCKET_SUFFIXES = listOf("-s3alias", "--ol-s3", ".mrap", "--x-s3", "--table-s3")

    /** `up.s3.style` against the bucket and endpoint it serves. */
    fun style(style: S3Style, bucket: String, endpoint: String): UploadProblem? =
        if (style == S3Style.VIRTUAL && ('.' in bucket || endpointIsIpv4(endpoint))) UploadProblem.VIRTUAL_REFUSED else null

    /**
     * `up.s3.key_id`, 3 to 128 bytes of printable ASCII without space, `/` or `,`. Those two break the
     * SigV4 `Authorization` header, and the board answers `ERROR` 12 `up.s3.key_id` for either.
     */
    fun keyId(value: String): UploadProblem? = printable(value, KEY_ID_MIN, KEY_ID_MAX)
        ?: if (value.any { it == '/' || it == ',' }) UploadProblem.KEY_ID_SEPARATOR else null

    /** `up.s3.secret`, 8 to 128 bytes of printable ASCII without space. */
    fun secret(value: String): UploadProblem? = printable(value, SECRET_MIN, SECRET_MAX)

    /** `up.sc.account`, 3 to 40 bytes of `[a-z0-9-]`, a letter or digit at each end, no `--`. */
    fun scAccount(value: String): UploadProblem? = slug(value, 3, 40, noDoubleDash = true)

    /** `up.sc.product`, 1 to 64 bytes of `[a-z0-9-]`, a letter or digit at each end. */
    fun scProduct(value: String): UploadProblem? = slug(value, 1, 64, noDoubleDash = false)

    /** `up.sc.service_account`, `<owner>--<name>`, at most 82 bytes, each half 2 or more bytes with no `--`. */
    fun scServiceAccount(value: String): UploadProblem? {
        if (value.length > 82 || value.length < 6) return UploadProblem.LENGTH
        if (!value.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return UploadProblem.CHARSET
        val at = value.indexOf("--")
        if (at < 0) return UploadProblem.FORMAT
        val owner = value.substring(0, at)
        val name = value.substring(at + 2)
        return if (slug(owner, 2, 82, noDoubleDash = true) == null && slug(name, 2, 82, noDoubleDash = true) == null) null else UploadProblem.FORMAT
    }

    /**
     * `up.sc.key`, exactly 40 bytes, `sck_`, 30 base62 characters, then the CRC-32 (IEEE, as zlib)
     * of those 30 characters in 6 base62 digits, most significant first, zero padded.
     */
    fun scKey(value: String): UploadProblem? {
        if (value.length != SC_KEY_BYTES) return UploadProblem.LENGTH
        if (!value.startsWith(SC_KEY_PREFIX)) return UploadProblem.FORMAT
        val body = value.substring(SC_KEY_PREFIX.length)
        if (!body.all { it in BASE62 }) return UploadProblem.CHARSET
        val random = body.substring(0, 30)
        return if (body.substring(30) == scChecksum(random)) null else UploadProblem.CHECKSUM
    }

    /** The 6 base62 digit checksum of the 30 random characters of an `sck_` key. */
    fun scChecksum(random: String): String {
        val crc = PortableCrc32().apply { update(random.encodeToByteArray()) }.value
        val out = CharArray(6)
        var n = crc
        for (i in 5 downTo 0) {
            out[i] = BASE62[(n % 62).toInt()]
            n /= 62
        }
        return out.concatToString()
    }

    /** `up.az.account`, 3 to 24 bytes of `[a-z0-9]`. */
    fun azAccount(value: String): UploadProblem? = when {
        value.length !in 3..24 -> UploadProblem.LENGTH
        !value.all(::lowerAlnum) -> UploadProblem.CHARSET
        else -> null
    }

    /** `up.az.container`, 3 to 63 bytes of `[a-z0-9-]`, a letter or digit at each end, no `--`. */
    fun azContainer(value: String): UploadProblem? = slug(value, 3, 63, noDoubleDash = true)

    /**
     * `up.az.sas`, the query string without a leading `?`, 1 to 512 bytes, then the commit rules of
     * "SAS rules". Every `&` part is `name=value` with both sides non empty and the name unique, as
     * firmware `validate_sas` reads it. [nowEpochS] is the phone clock, so a SAS that has already
     * expired is refused here, as the board refuses it against its own UTC.
     */
    fun sas(value: String, nowEpochS: Long?): UploadProblem? {
        if (value.isEmpty() || value.length > SAS_MAX) return UploadProblem.LENGTH
        if (!value.all { asciiAlnum(it) || it in SAS_CHARS }) return UploadProblem.CHARSET
        val parts = value.split('&')
        if (parts.any { val eq = it.indexOf('='); eq <= 0 || eq == it.length - 1 }) return UploadProblem.FORMAT
        val pairs = parts.map { it.substringBefore('=') to it.substringAfter('=') }
        val names = pairs.map { it.first }
        if (names.toSet().size != names.size) return UploadProblem.FORMAT
        val q = pairs.toMap()
        if (q["sv"].isNullOrEmpty() || q["sig"].isNullOrEmpty() || q["sr"] != "c") return UploadProblem.SAS_SCOPE
        if ("ss" in q || "srt" in q || "skoid" in q) return UploadProblem.SAS_SCOPE
        q["sp"]?.let { if (!sasPermissionsOk(it)) return UploadProblem.SAS_PERMISSIONS }
        q["se"]?.let { se ->
            val at = sasExpiry(se) ?: return UploadProblem.SAS_EXPIRY
            if (nowEpochS != null && at <= nowEpochS) return UploadProblem.SAS_EXPIRY
        }
        if (("sp" !in q || "se" !in q) && q["si"].isNullOrEmpty()) return UploadProblem.SAS_POLICY
        q["spr"]?.let { if (it != "https") return UploadProblem.SAS_PROTOCOL }
        return null
    }

    /** `a`, `c` and `w` in that order, each at most once, with `w` among them. */
    private fun sasPermissionsOk(sp: String): Boolean = sp.isNotEmpty() && 'w' in sp && Regex("a?c?w").matches(sp)

    /**
     * `YYYY-MM-DD`, `YYYY-MM-DDThh:mmZ` or `YYYY-MM-DDThh:mm:ssZ`, with `%3A` for `:`, as Unix seconds.
     * The year is 2020 to 2099, the range firmware `parse_iso8601` takes.
     */
    private fun sasExpiry(raw: String): Long? {
        val v = raw.replace("%3A", ":").replace("%3a", ":")
        val m = SE.matchEntire(v) ?: return null
        val (y, mo, d) = Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        val h = m.groupValues[4].ifEmpty { "0" }.toInt()
        val mi = m.groupValues[5].ifEmpty { "0" }.toInt()
        val s = m.groupValues[6].ifEmpty { "0" }.toInt()
        if (y !in 2020..2099 || mo !in 1..12 || d !in 1..daysIn(y, mo) || h > 23 || mi > 59 || s > 59) return null
        return daysFromCivil(y, mo, d) * 86_400L + h * 3600L + mi * 60L + s
    }

    private val SE = Regex("(\\d{4})-(\\d{2})-(\\d{2})(?:T(\\d{2}):(\\d{2})(?::(\\d{2}))?Z)?")

    /** `up.source_url` and `up.host_url`, the `owner.url` rules, `https://` only, at most 96 bytes. */
    fun httpsLink(value: String): UploadProblem? = when (SiteRules.check(SiteField.URL, value)) {
        null -> null
        space.opensensor.model.SiteProblem.TOO_LONG -> UploadProblem.LENGTH
        space.opensensor.model.SiteProblem.SCHEME -> UploadProblem.SCHEME
        space.opensensor.model.SiteProblem.CHARSET, space.opensensor.model.SiteProblem.CONTROL, space.opensensor.model.SiteProblem.ENCODING -> UploadProblem.CHARSET
        else -> UploadProblem.FORMAT
    }

    /** `up.host_name`, the `owner.provider` rules, UTF-8 at most 64 bytes. */
    fun hostName(value: String): UploadProblem? = when (SiteRules.check(SiteField.PROVIDER, value)) {
        null -> null
        space.opensensor.model.SiteProblem.TOO_LONG -> UploadProblem.LENGTH
        else -> UploadProblem.CHARSET
    }

    /**
     * A CA as the owner pastes it, PEM text of one or two `CERTIFICATE` blocks with only space, tab,
     * CR and LF around them, at most 4096 bytes. Each header ends its line, with at most one space
     * and one CR before the line feed, as the board's mbedtls PEM reader needs (firmware
     * `os_upload_config.cpp`, #284). Each body follows [pemBodyBytes]. The board also parses each
     * certificate as X.509, the phone checks the shape only.
     */
    fun caPem(pem: String): UploadProblem? {
        val bytes = pem.encodeToByteArray().size
        if (bytes == 0 || bytes > CA_PEM_MAX) return UploadProblem.LENGTH
        if (caBase64(pem).length > CA_BASE64_MAX) return UploadProblem.LENGTH
        var rest = pem
        var blocks = 0
        while (true) {
            rest = rest.trimStart { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
            if (rest.isEmpty()) break
            if (!rest.startsWith(PEM_BEGIN) || ++blocks > 2) return UploadProblem.CA_FORMAT
            rest = rest.removePrefix(PEM_BEGIN).removePrefix(" ").removePrefix("\r")
            if (!rest.startsWith('\n')) return UploadProblem.CA_FORMAT
            rest = rest.substring(1)
            val end = rest.indexOf(PEM_END)
            if (end < 0) return UploadProblem.CA_FORMAT
            val decoded = pemBodyBytes(rest.substring(0, end))
            if (decoded == null || decoded == 0) return UploadProblem.CA_FORMAT
            rest = rest.substring(end + PEM_END.length)
        }
        return if (blocks == 0) UploadProblem.CA_FORMAT else null
    }

    /**
     * The bytes one PEM body decodes to, or null when the board refuses it. Firmware
     * `pem_body_decode` (#285), which accepts exactly what the pinned mbedtls `mbedtls_base64_decode`
     * accepts (`tf-psa-crypto/utilities/base64.c`, Mbed TLS 4.1.1 in ESP-IDF 6.1.1). Lines end in LF
     * or CRLF, and spaces may stand only right before a line end or at the end of the body, so a line
     * of only spaces is a line end. A space followed by base64 data on its line, a tab, a bare CR and
     * any other character outside the base64 alphabet are refused, as are more than two `=`, a digit
     * after `=` and a body that is not whole groups of four. Bits below the last byte are ignored.
     */
    fun pemBodyBytes(body: String): Int? {
        var count = 0
        var equals = 0
        var digits = 0
        var i = 0
        while (i < body.length) {
            var spaces = false
            while (i < body.length && body[i] == ' ') {
                i++
                spaces = true
            }
            if (i == body.length) break
            val c = body[i]
            if (c == '\r' && i + 1 < body.length && body[i + 1] == '\n') {
                i += 2
                continue
            }
            if (c == '\n') {
                i++
                continue
            }
            if (spaces) return null
            count++
            if (c == '=') {
                if (++equals > 2) return null
            } else {
                if (equals != 0 || !isBase64Digit(c)) return null
                digits++
            }
            i++
        }
        return if (count % 4 == 0) digits * 6 / 8 else null
    }

    /** The `up.ca` value for a PEM, standard base64 with `=` padding. */
    fun caBase64(pem: String): String = Base64.encode(pem.encodeToByteArray())

    private const val PEM_BEGIN = "-----BEGIN CERTIFICATE-----"
    private const val PEM_END = "-----END CERTIFICATE-----"

    private fun isBase64Digit(c: Char) = asciiAlnum(c) || c == '+' || c == '/'

    /** Splits [endpoint] into scheme, host and port text (null without a port), or null without a scheme. */
    private fun endpointParts(endpoint: String): Triple<String, String, String?>? {
        val scheme = when {
            endpoint.startsWith("https://") -> "https"
            endpoint.startsWith("http://") -> "http"
            else -> return null
        }
        val rest = endpoint.substring(scheme.length + 3)
        val colon = rest.indexOf(':')
        return if (colon < 0) Triple(scheme, rest, null) else Triple(scheme, rest.substring(0, colon), rest.substring(colon + 1))
    }

    /** Firmware `ipv4_literal`, four dot separated octets 0 to 255, each `0` or without a leading zero. */
    private fun isIpv4(host: String): Boolean {
        val parts = host.split('.')
        return parts.size == 4 &&
            parts.all { p -> p.length in 1..3 && p.all { it in '0'..'9' } && (p.length == 1 || p[0] != '0') && p.toInt() <= 255 }
    }

    private fun isPrivateIpv4(host: String): Boolean {
        if (!isIpv4(host)) return false
        val (a, b) = host.split('.').map { it.toInt() }
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }

    private fun isLabel(label: String): Boolean = label.length in 1..63 && lowerAlnum(label.first()) && lowerAlnum(label.last())

    private fun slug(value: String, min: Int, max: Int, noDoubleDash: Boolean): UploadProblem? = when {
        value.length !in min..max -> UploadProblem.LENGTH
        !value.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } -> UploadProblem.CHARSET
        !lowerAlnum(value.first()) || !lowerAlnum(value.last()) || (noDoubleDash && "--" in value) -> UploadProblem.FORMAT
        else -> null
    }

    private fun printable(value: String, min: Int, max: Int): UploadProblem? = when {
        value.any { it.code !in 0x21..0x7E } -> UploadProblem.CHARSET
        value.length !in min..max -> UploadProblem.LENGTH
        else -> null
    }

    private fun asciiAlnum(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

    private fun lowerAlnum(c: Char) = c in 'a'..'z' || c in '0'..'9'

    private fun daysIn(y: Int, m: Int): Int = when (m) {
        2 -> if ((y % 4 == 0 && y % 100 != 0) || y % 400 == 0) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    /** Days since 1970-01-01 for a proleptic Gregorian date (Howard Hinnant's algorithm). */
    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }
}
