package space.opensensor.today

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import space.opensensor.data.history.carriesStateOf
import space.opensensor.data.history.stateOf
import space.opensensor.data.protocol.LiveReading
import space.opensensor.family.air.AirColumns
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.air
import space.opensensor.family.air.airNow
import space.opensensor.family.air.airStandsIn
import space.opensensor.model.Capability
import space.opensensor.model.LaunchCheck
import space.opensensor.model.Role
import space.opensensor.model.SensorFamily
import space.opensensor.model.Thing
import space.opensensor.model.ThingDatastream
import space.opensensor.model.stateGate
import space.opensensor.settings.DetailLevel
import kotlin.concurrent.Volatile

/**
 * How one family draws Today, picked by the Thing's capabilities through [HeroRegistry]. [Hero] fills the [TodayCard.NOW] slot. [simpleCards] sit after today so
 * far and [detailedCards] before the board card, so the shared cards never move. A presenter reads [TodayUiState] only, never
 * the transport, and is the same on Android and iOS.
 */
interface FamilyPresenter {
    /** Cards this family adds at every level. */
    fun simpleCards(state: TodayUiState): List<TodayCard>

    /** Cards this family adds in Detailed and Developer. */
    fun detailedCards(state: TodayUiState): List<TodayCard>

    /** The column whose sensor the family's cards read alone, so [TodayCard.SENSORS] lists the others. Null when they list every sensor. */
    fun headline(thing: Thing, reading: LiveReading? = null): ThingDatastream? = null

    /**
     * The columns of the [headline] sensor that no card of the family shows in [reading], so
     * [TodayCard.SENSORS] lists them. Empty when the family shows its headline sensor as usual.
     */
    fun unshown(thing: Thing, reading: LiveReading?): Set<String> = emptySet()

    /** The columns [TodayCard.METRICS] lists, those no other card of the page shows. Empty leaves the card out. */
    fun otherReadings(state: TodayUiState): List<ThingDatastream>

    /** True when the board card shows the LIVE temperature. */
    fun boardTemperature(state: TodayUiState): Boolean

    @Composable
    fun Hero(state: TodayUiState, modifier: Modifier)
}

/**
 * The UI half of a [SensorFamily]. A Thing with [capability], one [family] adds, gets [presenter].
 */
class FamilyUi(val family: SensorFamily, val capability: Capability, val presenter: FamilyPresenter)

/** The presenter of each installed family. Before [install] every Thing gets [GenericPresenter], see [LaunchCheck]. */
object HeroRegistry {
    @Volatile
    internal var installed: List<FamilyUi>? = null

    /** Makes [families] the ones that may draw Today, in the order they are asked. Two with one capability fail. */
    fun install(families: List<FamilyUi>) {
        require(families.distinctBy { it.capability }.size == families.size) { "two families draw Today for one capability" }
        installed = families
    }

    /** The first installed family's presenter whose capability is in [capabilities], else [GenericPresenter]. */
    fun presenterFor(capabilities: Set<Capability>): FamilyPresenter =
        LaunchCheck.installedOr(installed, "HeroRegistry", emptyList()).firstOrNull { it.capability in capabilities }?.presenter ?: GenericPresenter
}

/** The air family with its peacock hero and WHO moods, for a Thing whose LIVE shows PM2.5. */
val AirUi = FamilyUi(AirFamily, AirFamily.PARTICLES, AirPresenter)

/**
 * The air family. The peacock hero while LIVE shows the particle sensor, else the temperature
 * card. Ambient temperature, the other particle sizes and the size bins get their own cards, the last
 * two only when LIVE shows such a column of the sensor the hero reads. [TodayCard.METRICS] lists every
 * other measured column, such as CO2, so a new quantity needs no app change.
 */
object AirPresenter : FamilyPresenter {
    override fun headline(thing: Thing, reading: LiveReading?): ThingDatastream? = (reading?.airNow ?: thing.air)?.let { thing.datastream(it.pm25.name) }

    /** A sensor that stands in may measure more than particles, such as CO2, and no particle card shows that. */
    override fun unshown(thing: Thing, reading: LiveReading?): Set<String> {
        val air = reading?.takeIf { it.airStandsIn }?.airNow ?: return emptySet()
        val shown = (listOfNotNull(air.pm25, air.pm10, air.pm1) + air.bins).map { it.name }
        return thing.datastreams.filter { it.datastream.sensor?.procedure == air.pm25.sensor?.procedure }.mapTo(HashSet()) { it.name } - shown.toSet()
    }

    override fun simpleCards(state: TodayUiState): List<TodayCard> =
        if (state.showsAirCards && state.capabilities.ambientTemperature) listOf(TodayCard.ENVIRONMENT) else emptyList()

    override fun detailedCards(state: TodayUiState): List<TodayCard> =
        buildList {
            if (state.showsAirCards && particleSizes(state.reading).isNotEmpty()) add(TodayCard.READINGS)
            if (state.showsAirCards && particleBins(state.reading).isNotEmpty()) add(TodayCard.PARTICLES)
            if (otherReadings(state).isNotEmpty()) add(TodayCard.METRICS)
        }

    /**
     * Every [listable] column, in template order, less those of the hero, the particle,
     * temperature, other sensors and board cards. The CF=1 values and raw counts ([RAW_COUNT]) are
     * diagnostics, so only Developer lists them, and CF=1 only without the particle sizes card, which
     * shows them. A column whose sensor is absent, or whose status the sample lacks, is left out. Empty before the first sample.
     */
    override fun otherReadings(state: TodayUiState): List<ThingDatastream> {
        val thing = state.capabilities.thing ?: return emptyList()
        val reading = state.reading ?: return emptyList()
        val particles = state.showsAirCards
        val sizes = if (particles) particleSizes(reading) else emptyList()
        val shown = buildSet {
            if (particles) {
                headline(thing, reading)?.let { add(it.name) }
                sizes.mapTo(this) { it.name }
                particleBins(reading).mapTo(this) { it.second }
                if (sizes.isNotEmpty()) reading.airNow?.cf1.orEmpty().mapNotNullTo(this) { it?.name }
            }
            state.capabilities.temperature?.let { add(it.name) }
            // Without particles the hero shows the humidity, with them only the card of an air temperature does.
            if (!particles || state.capabilities.ambientTemperature) state.capabilities.humidity?.let { add(it.name) }
            state.otherSensors.flatMap { it.columns }.mapTo(this) { it.name }
            addAll(state.power.shown(state.level))
        }
        val cf1 = AirColumns.all(thing.template).flatMap { it.cf1 }.mapNotNull { it?.name }.toSet()
        return thing.listable(state.level).filter {
            it.name !in shown &&
                (state.level.developer || (it.name !in cf1 && it.datastream.unit != RAW_COUNT)) &&
                (thing.stateGate(it.name) == null || (reading.carriesStateOf(it.name) && reading.stateOf(it.name)?.absent != true))
        }
    }

    /** The unit of an uncalibrated sensor count. */
    private const val RAW_COUNT = "{raw_count}"

    override fun boardTemperature(state: TodayUiState): Boolean = true

    @Composable
    override fun Hero(state: TodayUiState, modifier: Modifier) {
        if (state.showsAirCards) {
            MetricHeroCard(state.airReading, state.reading, state.snapshot.liveAtEpochMs, state.level, modifier)
        } else {
            EnvironmentCard(state.liveSupport, state.capabilities, state.reading, state.snapshot.liveAtEpochMs, hero = true, modifier = modifier)
        }
    }
}

/**
 * Any thing without a family hero. [GenericMetricHero] shows the first primary column and
 * [TodayCard.METRICS] lists the rest, all from the template and the app profile.
 */
object GenericPresenter : FamilyPresenter {
    override fun simpleCards(state: TodayUiState): List<TodayCard> = emptyList()

    override fun detailedCards(state: TodayUiState): List<TodayCard> =
        if (otherReadings(state).isEmpty()) emptyList() else listOf(TodayCard.METRICS)

    override fun otherReadings(state: TodayUiState): List<ThingDatastream> = state.capabilities.thing?.let { otherReadings(it, state.level) }.orEmpty()

    /** Only a board's own temperature. A measured one is the hero or one of the other readings. */
    override fun boardTemperature(state: TodayUiState): Boolean {
        val thing = state.capabilities.thing ?: return true
        val temperature = state.capabilities.temperature ?: return false
        return temperature.datastream.role != Role.PHYSICAL_MEASUREMENT && temperature !in otherReadings(thing)
    }

    @Composable
    override fun Hero(state: TodayUiState, modifier: Modifier) = GenericMetricHero(state, modifier)
}

/** The column the generic hero shows, the primary of [thing], or null when it measures nothing. */
fun heroColumn(thing: Thing): ThingDatastream? = thing.primary

/**
 * The columns [TodayCard.METRICS] lists for a [thing] without a family hero. The primary columns after the hero, then every
 * other [listable] column at [level], in template order, less the power columns the board card shows.
 */
fun otherReadings(thing: Thing, level: DetailLevel = DetailLevel.DETAILED): List<ThingDatastream> {
    val skip = BoardPower.of(thing).shown(level) + setOfNotNull(heroColumn(thing)?.name)
    return thing.listable(level).filter { it.name !in skip }
}

/**
 * Every `physicalMeasurement` column LIVE shows for this thing, in template order. Developer adds the power columns of another role
 * the board card leaves out ([BoardPower.unshown]), such as a voltage without a state of charge.
 */
private fun Thing.listable(level: DetailLevel): List<ThingDatastream> {
    val power = if (level.developer) BoardPower.of(this).unshown(level) else emptySet()
    return datastreams.filter { it.datastream.liveKey in live.keys && (it.datastream.role == Role.PHYSICAL_MEASUREMENT || it.name in power) }
}
