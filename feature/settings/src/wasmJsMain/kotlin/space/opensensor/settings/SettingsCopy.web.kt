package space.opensensor.settings

import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.web_help_body
import space.opensensor.settings.resources.web_help_no_mail
import space.opensensor.settings.resources.web_info_settings
import space.opensensor.settings.resources.web_level_detailed
import space.opensensor.settings.resources.web_level_simple
import space.opensensor.settings.resources.web_not_saved
import space.opensensor.settings.resources.web_privacy
import space.opensensor.settings.resources.web_public_sensors_body
import space.opensensor.settings.resources.web_units_auto

/** The web app syncs nothing. Its words are in this source set's own catalogue. */
internal actual val settingsCopy: SettingsCopy = SettingsCopy(
    info = listOf(Res.string.web_info_settings),
    simpleLevel = Res.string.web_level_simple,
    detailedLevel = Res.string.web_level_detailed,
    unitsAuto = Res.string.web_units_auto,
    notSaved = Res.string.web_not_saved,
    publicSensors = Res.string.web_public_sensors_body,
    privacy = Res.string.web_privacy,
    helpBody = Res.string.web_help_body,
    helpNoMail = Res.string.web_help_no_mail,
    helpKnowsNoMail = false,
    policyFile = "files/privacy/privacy-policy-web.md",
)
