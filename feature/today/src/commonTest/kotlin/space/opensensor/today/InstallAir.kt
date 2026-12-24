package space.opensensor.today

import space.opensensor.family.air.AirFamily

/** Installs the air family with its hero, as the apps do at launch. */
internal fun installAir() {
    AirFamily.install()
    HeroRegistry.install(listOf(AirUi))
}
