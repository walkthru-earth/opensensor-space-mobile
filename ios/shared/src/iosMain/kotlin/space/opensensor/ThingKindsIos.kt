package space.opensensor

import space.opensensor.family.registry.AppFamilies
import space.opensensor.thing.ThingKinds

/** The app's Thing kinds, built once. Kotlin reads them here, Swift only starts them. */
internal val iosThingKinds: ThingKinds by lazy { AppFamilies.launch() }

/**
 * Installs every sensor family and builds the app's Thing kinds once, from [AppFamilies], the one list
 * both apps read (Android calls it in ThingModule). AppServices calls it before the engine or any
 * screen reads a metric. Nothing of the registry crosses to Swift.
 */
fun launchThingKinds() {
    iosThingKinds
}
