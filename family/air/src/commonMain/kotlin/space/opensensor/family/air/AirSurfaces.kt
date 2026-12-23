package space.opensensor.family.air

import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.carriesStateOf
import space.opensensor.data.protocol.LiveSample

/** The WHO step of [value], or null for a neutral metric, a scale that is not WHO shaped or a non-finite value. */
fun MetricSpec.stepOf(value: Double): WhoStep? = healthScale?.stepOf(value)

/** The mood of [value] on this metric's WHO scale, or null when it has no step. */
fun MetricSpec.moodOf(value: Double): AirMood? = stepOf(value)?.let { AirMood.of(it) }

/**
 * The particle cards (mood, PM2.5) apply with [AirFamily.PARTICLES], once a sample carries the
 * particle sensor state ([pmState]). A sample without the status key (the board has no such field)
 * or with the `nodata` class does not. A `null` status is no reading now, never a missing sensor, so
 * an overflow sample keeps the particle cards with their values cleared. Another particle sensor that
 * stands in for an absent one ([airNow]) keeps them too. A template that gates PM2.5 by no status
 * column ([pmGated]) gets them once a sample carries PM2.5 itself, even as `null`.
 */
fun DeviceCapabilities.showsAirCards(sample: LiveSample?): Boolean {
    if (AirFamily.PARTICLES !in capabilities) return false
    val reading = reading(sample) ?: return false
    val pm25 = reading.airNow?.pm25 ?: return false
    if (!reading.pmGated) return reading.carries(pm25.name)
    return reading.carriesStateOf(pm25.name) && reading.pmState?.absent != true
}
