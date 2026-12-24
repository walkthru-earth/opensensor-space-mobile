package space.opensensor.model

/**
 * The board templates the app ships, read from the raw JSON files under
 * `core/model/bundled`. `templates/` is a verbatim copy of opensensor-space-firmware `docs/shared/templates`, one
 * `<board>/<dict>.json` per board and the `index.json` that maps each `dict` to its file and `desc`, so
 * a new digest is a folder copy and a fixture refresh with no code change. Only the current digest of
 * each board is bundled. An unknown digest resolves only through a served template, and every template
 * renders with a profile [AppProfile.derive]d from it. Every lookup goes through [TemplateIndex.resolve].
 * `registry/` is a verbatim copy of the stac-opensensor property and scale registries, read as
 * [properties] and [scales].
 */
object BundledCatalog {
    private const val TEMPLATES = "templates/"
    private const val TEMPLATE_INDEX = "${TEMPLATES}index.json"
    private const val PROPERTY_REGISTRY = "registry/properties.json"
    private const val SCALE_REGISTRY = "registry/scales.json"

    /**
     * Every bundled template, in `index.json` order, each keyed by its `dict` and the `desc` the index
     * gives it. [templatesOf] requires that desc to equal the SHA-256 of the bundled bytes, which the
     * build computes, so the check runs on Android and iOS alike.
     */
    val templates: List<BoardTemplate> = templatesOf(BundledFiles.files)

    /**
     * The stac-opensensor property registry, `registry/properties.json` copied byte for byte from the
     * stac-opensensor commit `BundledRegistryBytesTest` pins.
     */
    val properties: PropertyRegistry by lazy { PropertyRegistry.parse(BundledFiles.files.getValue(PROPERTY_REGISTRY)) }

    /** The stac-opensensor scale registry, `registry/scales.json`, copied like [properties]. */
    val scales: ScaleRegistry by lazy { ScaleRegistry.parse(BundledFiles.files.getValue(SCALE_REGISTRY)) }

    init {
        require(templates.map { it.dict }.toSet().size == templates.size) { "two bundled templates share a dict" }
    }

    /**
     * The templates [files] lists in [TEMPLATE_INDEX]. Each file parses with the index `desc` and must
     * carry the index `dict` and `schema`, its bytes must hash to that `desc` in [sha256], and every
     * template file must be in the index.
     */
    internal fun templatesOf(files: Map<String, String>, sha256: Map<String, String> = BundledFiles.sha256): List<BoardTemplate> {
        val index = ModelJson.parseTemplateIndex(files.getValue(TEMPLATE_INDEX))
        val listed = index.map { TEMPLATES + it.href }.toSet()
        val stray = files.keys.filter { it.startsWith(TEMPLATES) && it != TEMPLATE_INDEX && it !in listed }
        require(stray.isEmpty()) { "bundled templates missing from index.json: $stray" }
        return index.map { entry ->
            val text = requireNotNull(files[TEMPLATES + entry.href]) { "index.json names a missing template ${entry.href}" }
            BoardTemplate.parse(text, desc = entry.desc).also {
                require(it.dict == entry.dict) { "${entry.href} carries dict ${it.dict}, index.json says ${entry.dict}" }
                require(it.schema == entry.schema) { "${entry.href} carries schema ${it.schema}, index.json says ${entry.schema}" }
                val digest = sha256[TEMPLATES + entry.href]
                require(digest == entry.desc) { "${entry.href} bytes hash to desc $digest, index.json says ${entry.desc}" }
            }
        }
    }

    /** The template for [dict] and [desc] among [served] and then the bundled ones, by [TemplateIndex.resolve]. */
    fun resolve(dict: String?, desc: String?, served: List<BoardTemplate> = emptyList()): BoardTemplate? =
        TemplateIndex.resolve(dict, desc, served, templates)

    /** The bundled template for [dict], or for [desc] when the caller has one, by [TemplateIndex.resolve]. */
    fun template(dict: String, desc: String? = null): BoardTemplate? = resolve(dict, desc)

    /** What LIVE shows for [dict], or null when no bundled template has it. */
    fun live(dict: String): LiveColumns? = template(dict)?.let { LiveColumns.of(it) }

    /**
     * The thing for [dict] and [desc]. Null when neither the bundled nor the [served] templates resolve
     * the key.
     */
    fun thing(
        uuid: String,
        dict: String,
        desc: String? = null,
        served: List<BoardTemplate> = emptyList(),
        collection: ThingCollection? = null,
        deviceId: Long? = null,
        h3Cell: String? = null,
        runtimeSampleIntervalS: Double? = null,
    ): Thing? {
        val template = resolve(dict, desc, served) ?: return null
        return Thing.join(uuid, template, collection, deviceId, h3Cell, runtimeSampleIntervalS)
    }
}
