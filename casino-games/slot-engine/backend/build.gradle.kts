import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Path
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    java
    checkstyle
    jacoco
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
    alias(libs.plugins.spotless)
    alias(libs.plugins.errorprone)
    alias(libs.plugins.pitest)
}

group = "com.gnovoab.casino"
version = "0.1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

// CVE-2026-118028 (tomcat-embed-core RewriteValve, CRITICAL) needs >= 11.0.29; 11.0.30 also fixes the
// later Tomcat advisories affecting 11.0.29. Boot 4.2.0 manages 11.0.27.
// Remove when the Spring Boot BOM manages >= 11.0.30 (Boot 4.2.1).
extra["tomcat.version"] = "11.0.30"

dependencyLocking {
    lockAllConfigurations()
}

checkstyle {
    toolVersion = "14.5.0"
    configFile = file("config/checkstyle/checkstyle.xml")
    maxWarnings = 0
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.boot:spring-boot-micrometer-tracing-opentelemetry")
    implementation("io.micrometer:micrometer-tracing-bridge-otel")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation(libs.springdoc.openapi.starter.webmvc.ui)
    implementation(libs.jspecify)
    implementation(libs.resilience4j.circuitbreaker)
    implementation(libs.resilience4j.retry)
    implementation(libs.resilience4j.bulkhead)

    runtimeOnly("org.postgresql:postgresql")

    errorprone(libs.errorprone.core)
    errorprone(libs.nullaway)

    // CVE-2026-102554 (Guava, HIGH): fixed in 33.7.2; error_prone_core pulls 32.1.3-jre. Compile-time only.
    constraints {
        annotationProcessor("com.google.guava:guava:33.7.2-jre")
        testAnnotationProcessor("com.google.guava:guava:33.7.2-jre")
    }

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.archunit)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.errorprone {
        option("NullAway:AnnotatedPackages", "com.gnovoab.casino")
        error("NullAway")
    }
}

spotless {
    java {
        googleJavaFormat()
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    finalizedBy(tasks.jacocoTestReport)
    // Restricted sandboxes block Mockito's self-attach and the system temp dir: load Mockito as a
    // Java agent at JVM start and keep test temp files under build/.
    val mockitoAgent = files(configurations.testRuntimeClasspath).filter { it.name.startsWith("mockito-core-") }
    val testTmp = temporaryDir
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        testTmp.mkdirs()
        listOf("-javaagent:${mockitoAgent.singleFile.absolutePath}", "-Djava.io.tmpdir=${testTmp.absolutePath}")
    })
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

// Single source of truth for the packages the coverage gate measures. Both the verification
// rule and verifyJacocoScope read this list, so they cannot drift apart.
// Gating is intentionally limited to feature/logic packages (auth, math, round, shared,
// walletclient, web), mirroring the casino/backend convention of gating domain packages rather
// than Spring config wiring classes (SecurityConfig/FlywayConfig/AuthConfig/RoundConfig/etc.),
// which are exercised by integration tests. verifyJacocoScope and the pitest threshold keep both
// gates non-vacuous.
val gatedPackageIncludes = listOf(
    "com.gnovoab.casino.slot.auth*",
    "com.gnovoab.casino.slot.math*",
    "com.gnovoab.casino.slot.round*",
    "com.gnovoab.casino.slot.shared*",
    "com.gnovoab.casino.slot.walletclient*",
    "com.gnovoab.casino.slot.web*"
)

// Guards against a vacuous coverage gate: the verification rule silently passes when its
// include patterns match no classes, so assert every include matches at least one measured line
// in the report. Matching mirrors JaCoCo's WildcardMatcher ('*' any sequence, '?' one char)
// applied to dotted PACKAGE element names.
val verifyJacocoScope = tasks.register("verifyJacocoScope") {
    group = "verification"
    description = "Fails if any jacocoTestCoverageVerification include matches no measured lines"
    val report: Provider<RegularFile> = tasks.jacocoTestReport.map { it.reports.xml.outputLocation.get() }
    val includes = gatedPackageIncludes
    inputs.file(report)
    dependsOn(tasks.jacocoTestReport)
    doLast {
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        val root = factory.newDocumentBuilder().parse(report.get().asFile).documentElement
        val totalLines = mutableMapOf<String, Int>()
        val matchers = includes.associateWith { pattern ->
            Regex(pattern.split(Regex("(?<=[*?])|(?=[*?])")).joinToString("") {
                when (it) {
                    "*" -> ".*"
                    "?" -> "."
                    else -> Regex.escape(it)
                }
            })
        }
        val packages = root.getElementsByTagName("package")
        for (i in 0 until packages.length) {
            val pkg = packages.item(i) as org.w3c.dom.Element
            val name = pkg.getAttribute("name").replace('/', '.')
            val counters = pkg.childNodes
            for (j in 0 until counters.length) {
                val node = counters.item(j)
                if (node is org.w3c.dom.Element && node.tagName == "counter" && node.getAttribute("type") == "LINE") {
                    val total = node.getAttribute("missed").toInt() + node.getAttribute("covered").toInt()
                    matchers.filter { it.value.matches(name) }
                        .forEach { totalLines.merge(it.key, total, Int::plus) }
                }
            }
        }
        val empty = includes.filter { (totalLines[it] ?: 0) == 0 }
        check(empty.isEmpty()) {
            "JaCoCo report measures no lines for includes $empty; the coverage gate would be vacuous"
        }
    }
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.jacocoTestReport, verifyJacocoScope)
    violationRules {
        rule {
            element = "PACKAGE"
            includes = gatedPackageIncludes
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = "0.85".toBigDecimal()
            }
            limit {
                counter = "BRANCH"
                value = "COVEREDRATIO"
                minimum = "0.80".toBigDecimal()
            }
        }
    }
}

tasks.check {
    dependsOn(tasks.jacocoTestCoverageVerification)
}

pitest {
    junit5PluginVersion.set("1.2.1")
    // Same intentional scope as gatedPackageIncludes: feature/logic packages only, not config wiring.
    targetClasses.set(
        listOf(
            "com.gnovoab.casino.slot.auth.*",
            "com.gnovoab.casino.slot.math.*",
            "com.gnovoab.casino.slot.round.*",
            "com.gnovoab.casino.slot.shared.*",
            "com.gnovoab.casino.slot.walletclient.*",
            "com.gnovoab.casino.slot.web.*"
        )
    )
    excludedTestClasses.set(listOf("*IntegrationTest", "*OpenApi*Test"))
    mutationThreshold.set(80)
    outputFormats.set(listOf("HTML", "XML"))
}

// Cacheable deterministic math certification: exact combinatorial proof (when stop space <= 10M)
// plus sharded 10,000,000-spin Monte Carlo against the production evaluator. Candidate reports are
// written to build/verification and compared byte-for-byte with the committed reports under
// src/main/resources/slots/verification so runtime/startup validation reads the certified checksum
// and an edited immutable pack is never silently re-certified. The full 10M run is intentionally
// kept out of ./gradlew check. For a brand-new SemVer report, opt in explicitly with
// -Pslot.math.verify.allowNewReport=true to generate a candidate under build/verification.
@CacheableTask
abstract class VerifySlotMathTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val gamesDir: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mathDir: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val committedVerificationDir: DirectoryProperty

    @get:OutputDirectory
    abstract val verificationDir: DirectoryProperty

    @get:Classpath
    abstract val toolClasspath: ConfigurableFileCollection

    @get:Input
    abstract val seed: Property<Long>

    @get:Input
    abstract val spinCount: Property<Long>

    @get:Input
    abstract val shardCount: Property<Int>

    @get:Input
    abstract val allowNewReport: Property<Boolean>

    @TaskAction
    fun runVerification() {
        val urls = toolClasspath.files.map { it.toURI().toURL() }.toTypedArray()
        URLClassLoader(urls, javaClass.classLoader).use { loader ->
            val main =
                loader.loadClass(
                    "com.gnovoab.casino.slot.math.verify.SlotMathVerificationMain"
                )
            val method =
                main.getMethod(
                    "run",
                    Path::class.java,
                    Path::class.java,
                    Path::class.java,
                    Path::class.java,
                    Long::class.javaPrimitiveType,
                    Long::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                )
            try {
                method.invoke(
                    null,
                    gamesDir.get().asFile.toPath(),
                    mathDir.get().asFile.toPath(),
                    verificationDir.get().asFile.toPath(),
                    committedVerificationDir.get().asFile.toPath(),
                    seed.get(),
                    spinCount.get(),
                    shardCount.get(),
                    allowNewReport.get()
                )
            } catch (ex: InvocationTargetException) {
                throw ex.targetException
            }
        }
    }
}

tasks.register<VerifySlotMathTask>("verifySlotMath") {
    group = "verification"
    description = "Certifies slot Math Packs with exact proof + deterministic sharded Monte Carlo"
    dependsOn(tasks.testClasses, tasks.processResources)
    val resourcesDir = layout.projectDirectory.dir("src/main/resources")
    gamesDir.set(resourcesDir.dir("slots/games"))
    mathDir.set(resourcesDir.dir("slots/math"))
    committedVerificationDir.set(resourcesDir.dir("slots/verification"))
    verificationDir.set(layout.buildDirectory.dir("verification"))
    toolClasspath.from(sourceSets.test.get().runtimeClasspath)
    seed.set(2026121701L)
    spinCount.set(10_000_000L)
    shardCount.set(8)
    allowNewReport.set(
        providers.gradleProperty("slot.math.verify.allowNewReport").map { it.toBoolean() }.orElse(false)
    )
}

tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    args("--spring.profiles.active=dev")
}
