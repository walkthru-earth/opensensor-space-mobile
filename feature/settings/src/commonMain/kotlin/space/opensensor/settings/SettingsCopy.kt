package space.opensensor.settings

import org.jetbrains.compose.resources.StringResource
import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.info_settings_body1
import space.opensensor.settings.resources.info_settings_body2
import space.opensensor.settings.resources.settings_level_detailed
import space.opensensor.settings.resources.settings_level_simple
import space.opensensor.settings.resources.settings_units_auto
import space.opensensor.strings.resources.info_privacy
import space.opensensor.strings.resources.setting_not_saved
import space.opensensor.strings.resources.Res as SharedRes

/** The lines of Settings that name the phone or what only the phone apps do. The web app has its own. */
internal class SettingsCopy(
    val info: List<StringResource>,
    val simpleLevel: StringResource,
    val detailedLevel: StringResource,
    /** Takes the name of the units in use. */
    val unitsAuto: StringResource,
    val notSaved: StringResource,
    val privacy: StringResource,
)

/** The words of both phone apps. */
internal val PhoneSettingsCopy: SettingsCopy = SettingsCopy(
    info = listOf(Res.string.info_settings_body1, Res.string.info_settings_body2),
    simpleLevel = Res.string.settings_level_simple,
    detailedLevel = Res.string.settings_level_detailed,
    unitsAuto = Res.string.settings_units_auto,
    notSaved = SharedRes.string.setting_not_saved,
    privacy = SharedRes.string.info_privacy,
)

internal expect val settingsCopy: SettingsCopy
