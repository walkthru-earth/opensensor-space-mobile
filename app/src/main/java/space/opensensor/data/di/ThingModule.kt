package space.opensensor.data.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import space.opensensor.data.coroutines.ApplicationScope
import space.opensensor.data.sync.DismissedSetups
import space.opensensor.data.sync.ThingSetupWatch
import space.opensensor.family.registry.AppFamilies
import space.opensensor.settings.SettingsRepository
import space.opensensor.thing.ThingKinds
import javax.inject.Singleton

/**
 * The app's Thing kinds, from [AppFamilies], the one list both apps read. Building it installs every
 * sensor family, so OpenSensorApplication injects it before anything reads a metric. iOS makes the
 * same call in ThingKindsIos.kt.
 */
@Module
@InstallIn(SingletonComponent::class)
object ThingModule {
    @Provides
    @Singleton
    fun provideThingKinds(): ThingKinds = AppFamilies.launch()

    /**
     * The one watch of which sensors ask for setup (#272). The scan feeds it in My devices, page 1
     * reads in [space.opensensor.data.DeviceLinkOwner], and MainActivity ends its session in onStop.
     * The settings keep the sensors whose wizard the owner closed.
     */
    @Provides
    @Singleton
    fun provideThingSetupWatch(settings: SettingsRepository, @ApplicationScope scope: CoroutineScope): ThingSetupWatch =
        ThingSetupWatch(DismissedSetups(settings.dismissedSetups, scope, settings::setSetupDismissed))
}
