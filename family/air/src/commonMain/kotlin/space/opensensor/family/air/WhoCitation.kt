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
val HealthScale.hasMoods: Boolean get() = source == WhoGuidelines.URL && WhoGuidelines.all.any { it.edges == edges }
