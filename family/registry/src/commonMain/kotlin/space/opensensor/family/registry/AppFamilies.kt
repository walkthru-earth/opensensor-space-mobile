package space.opensensor.family.registry

import space.opensensor.data.history.Metrics
import space.opensensor.publicfeed.DiscoverCollection
import space.opensensor.thing.OpenSensorBoardKind
import space.opensensor.thing.ThingKind
import space.opensensor.thing.ThingKinds
import space.opensensor.today.AirUi
import space.opensensor.today.FamilyUi
import space.opensensor.today.HeroRegistry

/**
 * The sensor families and Thing kinds of the app, the one list Android and iOS both read. A new family
 * is one line in [FAMILIES] (docs/devices-and-discovery.md, Adding a device family). Plain lists with no
 * self registration, since Kotlin/Native would never load a family nothing names.
 */
object AppFamilies {
    /** Every sensor family. A Thing that fits several gets the hero of the first. */
    val FAMILIES: List<FamilyUi> = listOf(AirUi)

    /** Every Thing kind, in recognition order. */
    val KINDS: List<ThingKind> = listOf(OpenSensorBoardKind)

    /**
     * Installs [families] and gives the app's Thing kinds. Each app calls it once at launch, before
     * anything reads a metric. Fails when two families claim one metric, Discover column or hero.
     */
    fun launch(families: List<FamilyUi> = FAMILIES): ThingKinds {
        Metrics.install(families.map { it.family })
        DiscoverCollection.installBundled(families.flatMap { it.family.discoverColumns })
        HeroRegistry.install(families)
        return ThingKinds(KINDS)
    }
}
