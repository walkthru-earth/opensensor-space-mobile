package space.opensensor.settings

import org.jetbrains.compose.resources.StringResource
import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.info_settings_body1
import space.opensensor.settings.resources.info_settings_body2
import space.opensensor.settings.resources.settings_help_body
import space.opensensor.settings.resources.settings_help_no_mail
import space.opensensor.settings.resources.settings_level_detailed
import space.opensensor.settings.resources.settings_level_simple
import space.opensensor.settings.resources.settings_public_sensors_body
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
    /** What stops with Show public sensors. */
    val publicSensors: StringResource,
    val privacy: StringResource,
    val helpBody: StringResource,
    /** Takes the contact address. */
    val helpNoMail: StringResource,
    /** Whether the system says that no email app opened. A browser does not, so [helpNoMail] then always shows. */
    val helpKnowsNoMail: Boolean,
    /** The bundled privacy policy, under the module's resources. */
    val policyFile: String,
)

/** The words of both phone apps. */
internal val PhoneSettingsCopy: SettingsCopy = SettingsCopy(
    info = listOf(Res.string.info_settings_body1, Res.string.info_settings_body2),
    simpleLevel = Res.string.settings_level_simple,
    detailedLevel = Res.string.settings_level_detailed,
    unitsAuto = Res.string.settings_units_auto,
    notSaved = SharedRes.string.setting_not_saved,
    publicSensors = Res.string.settings_public_sensors_body,
    privacy = SharedRes.string.info_privacy,
    helpBody = Res.string.settings_help_body,
    helpNoMail = Res.string.settings_help_no_mail,
    helpKnowsNoMail = true,
    policyFile = "files/privacy/privacy-policy.md",
)

internal expect val settingsCopy: SettingsCopy
