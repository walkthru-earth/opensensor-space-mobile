package space.opensensor.family.air

import space.opensensor.data.history.Metrics
import space.opensensor.model.BoardTemplate
import space.opensensor.model.Capability
import space.opensensor.model.Derivation
import space.opensensor.model.DerivedMetric
import space.opensensor.model.DiscoverColumn
import space.opensensor.model.LocalizedText
import space.opensensor.model.Role
import space.opensensor.model.RowCheck
import space.opensensor.model.RowFormula
import space.opensensor.model.SensorFamily
import space.opensensor.model.Thing
import space.opensensor.publicfeed.DiscoverCollection

/**
 * The air family, what it adds to the generic core through [SensorFamily]. It finds its
 * columns by `opensensor:property` ([AirColumns]), never by name, so any board that declares those
 * properties gets it with no app change. A template that stores a Plantower CF=1 PM2.5 and RH gets the
 * US EPA corrected PM2.5 ([EpaPm25Correction], #92), a corrected view of its PM2.5 that shares its
 * scale and primary flag. Nothing stored changes. Scales come from the template and the registries,
 * never from this family. A Thing gets [PARTICLES] by property too.
 *
 * The EPA NowCast for short PM windows ([PmNowCast], #93) and the quality checks for suspect PM
 * readings ([QcRules], [LiveQc], #91) live here too, next to the correction.
 */
object AirFamily : SensorFamily {
    /** A Thing whose LIVE shows a physical PM2.5 ([AirProperty.PM25]) on the PM2.5 scale, the particle cards. */
    val PARTICLES = Capability("particles")

    /** The corrected PM2.5 id, a stable tier key. */
    const val PM25_CORRECTED_ID = "pm25_epa"

    /** The `derived.method` of the corrected PM2.5. */
    const val EPA_METHOD = "us-epa-pm25-2021"

    /*
     * The bundled CoreS3 and Waveshare column names, for tests, previews and the benchmark. The family
     * itself reads columns by property ([AirColumns]).
     */
    const val PM25_CF1 = "pm25_cf1_ug_m3"
    const val PM25 = "pm25_ug_m3"
    const val RELATIVE_HUMIDITY = "relative_humidity_percent"
    const val PM1 = "pm1_ug_m3"
    const val PM10 = "pm10_ug_m3"

    /** The bundled CoreS3 count bin names, per 0.1 L, from the smallest size up, for tests. */
    val PARTICLE_BINS: List<String> = listOf("gt03", "gt05", "gt10", "gt25", "gt50", "gt100").map { "particles_${it}_per_01l" }

    override val derivedUnits = mapOf(PM25_CORRECTED_ID to "ug/m3")

    /** Raise it with a change of the correction. 0 keeps the signature of every day already derived. */
    override val derivedVersion = 0

    override fun derive(template: BoardTemplate): List<DerivedMetric> {
        val air = AirColumns.all(template).firstOrNull { it.epa } ?: return emptyList()
        val cf1 = air.pm25Cf1 ?: return emptyList()
        val rh = air.humidity ?: return emptyList()
        val corrected = cf1.copy(
            name = PM25_CORRECTED_ID,
            fieldId = null,
            liveKey = null,
            unitLabel = null,
            derived = Derivation(listOf(cf1.name, rh.name), EPA_METHOD),
        )
        return listOf(DerivedMetric(corrected, label = CORRECTED_LABEL, formula = EpaFormula, viewOf = air.pm25.name))
    }

    /**
     * The stored quality checks (#91) of each particle sensor of [template], picked by its model and so the
     * same on every board. A Plantower sensor has [AirQc], a SEN63C or SPS30 [SensirionQc]. Each reads
     * and judges the columns of its own sensor. A model without rules has no check.
     */
    override fun rowChecks(template: BoardTemplate): List<RowCheck> = AirColumns.all(template).mapNotNull { air ->
        val procedure = air.pm25.sensor?.procedure ?: return@mapNotNull null
        val own = template.datastreams.filter { it.sensor?.procedure == procedure }
        val judged = own.mapTo(LinkedHashSet()) { it.name }
        when (procedure) {
            in AirProperty.PLANTOWER -> AirQc(air.pm1?.name, air.pm25.name, air.pm10?.name, air.humidity?.name, air.bins.map { it.name }, judged)
            in SensirionQc.PROCEDURES -> {
                val status = own.firstOrNull { ds -> ds.bitfields.any { it.name == SensirionQc.FAN_WARNING_FIELD } }
                val fan = status?.bitfields?.firstOrNull { it.name == SensirionQc.FAN_WARNING_FIELD }?.let { 1L shl it.offset } ?: 0L
                SensirionQc(procedure, air.pm25.name, air.pm10?.name, air.humidity?.name, status?.name, fan, judged)
            }
            else -> null
        }
    }

    override fun capabilitiesOf(thing: Thing): Set<Capability> = buildSet {
        val air = thing.air ?: return@buildSet
        if (thing.showsPm25Live(air)) add(PARTICLES)
    }

    override val discoverColumns: List<DiscoverColumn> get() = AirDiscover.COLUMNS

    /**
     * Installs this family alone, for the tests of the modules below `:family:registry`. The apps install
     * every family through `AppFamilies.launch` there.
     */
    fun install() {
        Metrics.install(listOf(this))
        DiscoverCollection.installBundled(discoverColumns)
    }

    /** The PM2.5 of [air] is a physical measurement on the WHO PM2.5 scale that LIVE shows. */
    private fun Thing.showsPm25Live(air: AirColumns): Boolean {
        val pm25 = datastream(air.pm25.name) ?: return false
        return pm25.scale?.id == WhoGuidelines.PM25.id && pm25.datastream.role == Role.PHYSICAL_MEASUREMENT && pm25.datastream.liveKey in live.keys
    }

    /** The words of `pm25_corrected` in `:ui:designsystem`, which every chart and card shows. */
    private val CORRECTED_LABEL = LocalizedText(mapOf("en" to "PM2.5 corrected", "ar" to "PM2.5 مصحح"))

    private object EpaFormula : RowFormula {
        override fun valueOf(primary: Double, second: Double?): Double? = EpaPm25Correction.correct(primary, second)
    }
}
