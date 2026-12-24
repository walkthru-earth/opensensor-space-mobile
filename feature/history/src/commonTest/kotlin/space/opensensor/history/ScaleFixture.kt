package space.opensensor.history

import space.opensensor.data.history.MetricSpec
import space.opensensor.family.air.WhoGuidelines
import space.opensensor.model.HealthScale
import space.opensensor.model.LocalizedText
import space.opensensor.model.Scale
import space.opensensor.model.ScaleStep

/** A soil board's metric on a published scale that is not WHO, with four steps, its own colours and an 8 hour period. */
internal object ScaleFixture {
    const val SOURCE = "https://example.org/soil-moisture-scale"

    private fun step(upper: Double?, en: String, ar: String, color: String?) = ScaleStep(upper, LocalizedText(mapOf("en" to en, "ar" to ar)), color)

    private val steps = listOf(
        step(0.1, "Dry", "جاف", "C8A165"),
        step(0.2, "Moist", "رطب", "7FB77E"),
        step(0.4, "Wet", "مبتل", "3A7CA5"),
        step(null, "Soaked", "مشبع", null),
    )

    fun scale(count: Int = 4, period: String? = "PT8H", guideline: Double? = null): HealthScale {
        val shown = if (count == 4) steps else (1 until count).map { step(it / 10.0, "Level $it", "مستوى $it", "3A7CA5") } + step(null, "Level $count", "مستوى $count", "3A7CA5")
        return checkNotNull(HealthScale.of(Scale("soil-moisture-fixture", SOURCE, shown, unit = "m3/m3", period = period, guideline = guideline)))
    }

    /** A scale cited to WHO that is not one of the two PM ones, as WHO 2021 nitrogen dioxide would be. */
    fun whoCited(guideline: Double? = 25.0): MetricSpec {
        val named = listOf(
            step(25.0, "Within the WHO guideline", "ضمن إرشاد منظمة الصحة العالمية", "C6EBA8"),
            step(50.0, "Within WHO interim target 2", "ضمن الهدف المرحلي 2 لمنظمة الصحة العالمية", "F2A14A"),
            step(null, "Above every WHO target", "فوق كل أهداف منظمة الصحة العالمية", "5C1A33"),
        )
        val scale = HealthScale.of(Scale("who-2021-no2", WhoGuidelines.URL, named, unit = "ug/m3", period = "P1D", guideline = guideline))
        return MetricSpec(id = "no2", column = "no2", label = "Nitrogen dioxide", unit = "µg/m³", sourceUnit = "ug/m3", healthScale = scale, primary = true, decimals = 0)
    }

    fun metric(scale: HealthScale? = scale(), decimals: Int = 2) = MetricSpec(
        id = "soil_moisture",
        column = "soil_moisture",
        label = "Soil moisture",
        unit = "m³/m³",
        sourceUnit = "m3/m3",
        healthScale = scale,
        primary = true,
        decimals = decimals,
    )
}
