package space.opensensor.family.air

import space.opensensor.model.HealthScale

/** A web address on the WHO site, the way a published scale cites its source. */
private val WHO_ADDRESS = Regex("^https?://([a-z0-9-]+\\.)*who\\.int(/.*)?$", RegexOption.IGNORE_CASE)

/**
 * True when WHO published this scale, by its source alone, whatever it measures. Its step names may
 * name WHO, so Simple leaves them out. It says nothing about moods, see [hasMoods].
 */
val HealthScale.citesWho: Boolean get() = WHO_ADDRESS.matches(source)

/**
 * True when this scale speaks in moods, the peacock and the WHO colours, that is when it is one of the two
 * WHO 2021 PM scales by source and edges, the rule of `StepScale.who`. Another WHO scale, such as one
 * for nitrogen dioxide, has none, and six steps alone do not give a scale any.
 */
val HealthScale.hasMoods: Boolean get() = whoPm != null

/**
 * True when the line a chart draws for this scale is the WHO 24 hour guideline, so it may be labelled as
 * WHO's. A scale that [hasMoods] but declares another guideline draws its line there, which is not WHO's.
 */
val HealthScale.hasWhoLine: Boolean get() = whoPm?.line == line

/** The bundled WHO PM scale with this scale's source and edges, or null. */
private val HealthScale.whoPm: HealthScale? get() = if (source == WhoGuidelines.URL) WhoGuidelines.all.firstOrNull { it.edges == edges } else null
