package space.opensensor.family.air

import space.opensensor.model.HealthScale
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.publicfeed.StepScale

/**
 * The Collection the air family ships for a feed that has none (the OpenAQ
 * manifest feed) and for each column a published one does not list, installed as [DiscoverCollection.BUNDLED] by [AirFamily.install]. It ties
 * each feed property id the air family knows to its `opensensor:property`, so Discover labels it
 * from the property registry, and names the registry's WHO 2021 scales for PM2.5 and PM10. Their
 * edges, colours and step names come from the bundled scale registry, never from a copy here.
 */
object AirDiscover {
    /**
     * The feed property ids the air family knows, each to its `opensensor:property` URI. The count
     * bins are the OpenAQ `um<size>` parameters, `um003` for particles larger than 0.3 µm.
     */
    val PROPERTIES: Map<String, String> = mapOf(
        "pm25" to AirProperty.PM25,
        "pm10" to AirProperty.PM10,
        "pm1" to AirProperty.PM1,
        "no2" to AirProperty.NITROGEN_DIOXIDE,
        "temperature" to AirProperty.AIR_TEMPERATURE,
        "humidity" to AirProperty.RELATIVE_HUMIDITY,
        "pressure" to AirProperty.AIR_PRESSURE,
        "co2" to AirProperty.CARBON_DIOXIDE,
    ) + listOf("um003", "um005", "um010", "um025", "um050", "um100").zip(AirProperty.PARTICLE_COUNTS)

    /** The registry scale of each feed property that has one. */
    private val SCALES: Map<String, String> = mapOf(
        "pm25" to WhoGuidelines.PM25_ID,
        "pm10" to WhoGuidelines.PM10_ID,
    )

    /** The Collection, for [DiscoverCollection.installBundled]. */
    val COLLECTION: String by lazy {
        val columns = PROPERTIES.entries.joinToString(",") { (id, uri) ->
            val scale = SCALES[id]?.let { ""","opensensor:scale":"$it"""" }.orEmpty()
            """{"name":"${id}__mean","opensensor:property":"$uri"$scale}"""
        }
        """{"type":"Collection","id":"discover-cells-bundled","item_assets":{"data":{"table:columns":[$columns]}}}"""
    }
}

/**
 * The WHO guideline scale this scale is, for the mood surfaces (Simple mode), by [whoPmScale] like History.
 * A closed last step is not the WHO scale.
 */
val StepScale.who: HealthScale?
    get() = if (scale.steps.last().upper == null) whoPmScale(scale.source, edges) else null

/** True when WHO published this scale, whatever it measures, so Simple leaves its step names out, the rule of [citesWho]. */
val StepScale.citesWho: Boolean get() = citesWho(scale.source)

/** True when this scale's guideline is the WHO one, so its mark may say WHO, the rule of [hasWhoLine]. */
val StepScale.hasWhoLine: Boolean get() = who?.let { guideline == null || guideline == it.line } == true
