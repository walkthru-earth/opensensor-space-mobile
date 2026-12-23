import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.work.DisableCachingByDefault

/**
 * The public address of the privacy policy, the Gradle property [PROPERTY] in the root
 * `gradle.properties`. Blank means none is published yet, and both apps then show the bundled text.
 * `:feature:settings` turns it into the one value both apps read ([GeneratePrivacyPolicyUrl]), and a
 * store build fails without it ([registerStorePrivacyPolicyCheck]).
 */
object PrivacyPolicyUrl {
    const val PROPERTY: String = "opensensor.privacyPolicyUrl"

    private val HTTPS = Regex("^https://([a-z0-9-]+(?:\\.[a-z0-9-]+)+)(/[A-Za-z0-9._~/-]*)?$")

    /** Names that RFC 2606 and RFC 6761 keep for examples and tests, so never a real page. */
    private val RESERVED = Regex("(^|\\.)(example(\\.[a-z]+)?|invalid|test|localhost|local)$")

    /** Why [url] cannot be the policy address, or null when it can. Blank is a problem too. */
    fun problem(url: String): String? {
        if (url.isBlank()) return "$PROPERTY is not set"
        val host = HTTPS.matchEntire(url)?.groupValues?.get(1) ?: return "$PROPERTY is not a plain https address"
        return if (RESERVED.containsMatchIn(host) || host.substringAfterLast('.').none { it.isLetter() }) "$PROPERTY is a placeholder address" else null
    }
}

/** The configured address, blank when there is none. */
val Project.privacyPolicyUrl: Provider<String>
    get() = providers.gradleProperty(PrivacyPolicyUrl.PROPERTY).map(String::trim).orElse("")

/** Writes `PRIVACY_POLICY_URL` for `:feature:settings`. A set address that is not a real one fails every build. */
@DisableCachingByDefault(because = "Writes one line")
abstract class GeneratePrivacyPolicyUrl : DefaultTask() {
    @get:Input
    abstract val url: Property<String>

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val value = url.get()
        if (value.isNotEmpty()) PrivacyPolicyUrl.problem(value)?.let { throw GradleException(it) }
        val dir = output.get().asFile.resolve("space/opensensor/settings").apply { mkdirs() }
        dir.resolve("PrivacyPolicyUrl.kt").writeText("package space.opensensor.settings\n\ninternal const val PRIVACY_POLICY_URL: String = \"$value\"\n")
    }
}

/**
 * Registers `checkStorePrivacyPolicy`, which fails without a real address. Google Play and the App
 * Store both need it (docs/store-compliance.md). Only store builds depend on it, so the rolling APK
 * and local builds keep working while the address is blank.
 */
fun Project.registerStorePrivacyPolicyCheck(): TaskProvider<CheckStorePrivacyPolicy> =
    tasks.register("checkStorePrivacyPolicy", CheckStorePrivacyPolicy::class.java) {
        group = "verification"
        description = "Fails when a store build has no published privacy policy address"
        url.set(privacyPolicyUrl)
    }

@DisableCachingByDefault(because = "Writes nothing")
abstract class CheckStorePrivacyPolicy : DefaultTask() {
    @get:Input
    abstract val url: Property<String>

    @TaskAction
    fun check() {
        PrivacyPolicyUrl.problem(url.get())?.let {
            throw GradleException("A store build needs the public privacy policy address. $it. Set it in gradle.properties once the policy is live (docs/store-compliance.md).")
        }
    }
}
