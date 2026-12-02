package space.opensensor.data.history

/**
 * A file footer's link to its board template, the full [desc] (`template.sha256`) the bytes must hash
 * to, the footer [dict] (`dictionary.sha256`) and the [href] (`template.href`) to fetch them from.
 * `TemplateHrefs` in `:core:templates` fetches it (#260).
 */
data class TemplateLink(val desc: String, val dict: String?, val href: String) {
    companion object {
        /** The most descs one app run fetches from footer hrefs. A real fleet has a handful of templates. */
        const val MAX_DESCS = 64

        /** The link of [footer], null for no footer or an href that is not a non empty string. */
        fun of(footer: OpenSensorFooter?): TemplateLink? {
            val desc = footer?.templateSha256 ?: return null
            val href = footer.templateHref ?: return null
            return TemplateLink(desc.lowercase(), footer.dictionarySha256?.lowercase(), href)
        }

        /**
         * The firmware template host and path, `https://raw.githubusercontent.com/walkthru-earth/
         * opensensor-space-firmware/<40 hex commit>/docs/shared/templates/<board>/<dict>.json`, as the
         * firmware footer writes it (`kTemplateHref`, firmware `tools/pinned_uris.py`). The file is named
         * by the 64 hex dict, and its bytes hash to the desc. No port, user, query, fragment, escape or
         * dot segment fits.
         */
        private val FIRMWARE_TEMPLATE = Regex(
            "^https://raw\\.githubusercontent\\.com/walkthru-earth/opensensor-space-firmware/[0-9a-f]{40}" +
                "/docs/shared/templates/[a-z0-9][a-z0-9-]*/[0-9a-f]{64}\\.json$",
        )

        /** True when [href] is an https link on the firmware template host, the only one fetched. */
        fun isFirmwareTemplate(href: String): Boolean = FIRMWARE_TEMPLATE.matches(href)
    }
}
