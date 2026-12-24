import com.diffplug.gradle.spotless.SpotlessExtension
import com.gnovoab.virtualsports.football.gate.JacocoScopeGate
import info.solidsoft.gradle.pitest.PitestPluginExtension
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.springframework.boot.gradle.tasks.run.BootRun

plugins {
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spring.dependency.management) apply false
    alias(libs.plugins.spotless) apply false
    alias(libs.plugins.errorprone) apply false
    alias(libs.plugins.pitest) apply false
}

val catalog = libs

allprojects {
    group = "com.gnovoab.virtualsports.football"
    version = "0.1.0-SNAPSHOT"
}

subprojects {
    val basePackage =
        when (name) {
            "engine" -> "com.gnovoab.virtualsports.football.engine"
            "sportsbook" -> "com.gnovoab.virtualsports.football.sportsbook"
            else -> error("Unknown football module: $name")
        }

    apply(plugin = "java")
    apply(plugin = "checkstyle")
    apply(plugin = "jacoco")
    apply(plugin = "org.springframework.boot")
    apply(plugin = "io.spring.dependency-management")
    apply(plugin = "com.diffplug.spotless")
    apply(plugin = "net.ltgt.errorprone")
    apply(plugin = "info.solidsoft.pitest")

    repositories {
        mavenCentral()
    }

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion = JavaLanguageVersion.of(21)
        }
    }

    dependencyLocking {
        lockAllConfigurations()
    }

    extensions.configure<org.gradle.api.plugins.quality.CheckstyleExtension> {
        toolVersion = "14.5.0"
        configFile = rootProject.file("config/checkstyle/checkstyle.xml")
        maxWarnings = 0
    }

    dependencies {
        add("implementation", "org.springframework.boot:spring-boot-starter-web")
        add("implementation", "org.springframework.boot:spring-boot-starter-validation")
        add("implementation", "org.springframework.boot:spring-boot-starter-security")
        add("implementation", "org.springframework.boot:spring-boot-starter-data-jpa")
        add("implementation", "org.springframework.boot:spring-boot-starter-actuator")
        add("implementation", "org.flywaydb:flyway-core")
        add("implementation", "org.flywaydb:flyway-database-postgresql")
        add("implementation", "org.springframework.boot:spring-boot-micrometer-tracing-opentelemetry")
        add("implementation", "io.micrometer:micrometer-tracing-bridge-otel")
        add("implementation", "io.micrometer:micrometer-registry-prometheus")
        add("implementation", "org.springframework.boot:spring-boot-starter-kafka")
        add("implementation", catalog.springdoc.openapi.starter.webmvc.ui)
        add("implementation", catalog.jspecify)
        if (name == "sportsbook") {
            add("implementation", catalog.resilience4j.circuitbreaker)
            add("implementation", catalog.resilience4j.retry)
            add("implementation", catalog.resilience4j.bulkhead)
        }

        add("runtimeOnly", "org.postgresql:postgresql")

        add("errorprone", catalog.errorprone.core)
        add("errorprone", catalog.nullaway)

        add("testImplementation", "org.springframework.boot:spring-boot-starter-test")
        add("testImplementation", "org.springframework.boot:spring-boot-starter-webmvc-test")
        add("testImplementation", "org.springframework.security:spring-security-test")
        add("testImplementation", "org.springframework.kafka:spring-kafka-test")
        add("testImplementation", "org.springframework.boot:spring-boot-testcontainers")
        add("testImplementation", catalog.testcontainers.postgresql)
        add("testImplementation", catalog.testcontainers.kafka)
        add("testImplementation", catalog.testcontainers.junit.jupiter)
        add("testImplementation", catalog.archunit)
        add("testImplementation", catalog.wiremock.standalone)
        add("testRuntimeOnly", "org.junit.platform:junit-platform-launcher")

        // kafka-clients pulls lz4-java and snappy-java transitively at versions flagged by the
        // Trivy HIGH scan (CVE-2026-106451, CVE-2026-108106, CVE-2026-93451). Constrain both
        // modules to patched releases for every football module's runtime classpath.
        constraints {
            add("implementation", catalog.lz4.java)
            add("implementation", catalog.snappy.java)
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.release.set(21)
        options.errorprone {
            option("NullAway:AnnotatedPackages", basePackage)
            error("NullAway")
        }
    }

    extensions.configure<SpotlessExtension> {
        java {
            googleJavaFormat()
            removeUnusedImports()
            trimTrailingWhitespace()
            endWithNewline()
        }
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform {
            if (name == "test") {
                excludeTags("live")
            }
        }
        if (name != "liveAdr007Test") {
            finalizedBy(tasks.named("jacocoTestReport"))
        }
        // Restricted sandboxes block Mockito's self-attach and the system temp dir: load Mockito as
        // a Java agent at JVM start and keep test temp files under build/.
        val mockitoAgent =
            files(configurations.named("testRuntimeClasspath")).filter { it.name.startsWith("mockito-core-") }
        val testTmp = temporaryDir
        jvmArgumentProviders.add(CommandLineArgumentProvider {
            testTmp.mkdirs()
            listOf("-javaagent:${mockitoAgent.singleFile.absolutePath}", "-Djava.io.tmpdir=${testTmp.absolutePath}")
        })
    }

    if (name == "sportsbook") {
        val standardTest = tasks.named<Test>("test")
        tasks.register<Test>("liveAdr007Test") {
            group = "verification"
            description =
                "Opt-in live cross-service verification of ADR-007 refund paths against a built casino/backend bootJar"
            shouldRunAfter(standardTest)
            testClassesDirs = standardTest.get().testClassesDirs
            classpath = standardTest.get().classpath
            useJUnitPlatform { includeTags("live") }
            // The live task starts an external casino bootJar and discovers it outside Gradle
            // inputs; always execute so UP-TO-DATE cannot hide a changed casino jar/runtime.
            outputs.upToDateWhen { false }
            val liveJar = providers.systemProperty("casino.live.jar").orNull
            if (liveJar != null) {
                systemProperty("casino.live.jar", liveJar)
            }
        }
    }

    tasks.named<JacocoReport>("jacocoTestReport") {
        dependsOn(tasks.named("test"))
        reports {
            xml.required.set(true)
            html.required.set(true)
        }
    }

    // Canonical gate scope: derived from src/main/java production packages for JaCoCo and Pitest.
    val productionSourceDir = layout.projectDirectory.dir("src/main/java").asFile
    val productionSourceFiles =
        fileTree(productionSourceDir) { include("**/*.java") }.files
    val productionPackages =
        JacocoScopeGate.deriveProductionPackages(
            productionSourceFiles, productionSourceDir, basePackage)
    val gatedPackageIncludes = productionPackages

    val verifyJacocoScope = tasks.register("verifyJacocoScope") {
        group = "verification"
        description =
            "Fails if any production package is ungated, unmatched or has zero measured JaCoCo lines"
        val report: Provider<RegularFile> =
            tasks.named<JacocoReport>("jacocoTestReport").map {
                it.reports.xml.outputLocation.get()
            }
        val includes = gatedPackageIncludes
        val sourceDir = productionSourceDir
        inputs.file(report)
        inputs.dir(sourceDir)
        dependsOn(tasks.named("jacocoTestReport"))
        doLast {
            // Rescan production sources at execution time so a new package cannot be masked by a
            // stale configuration-cache value; stale includes fail as an ungated package.
            val currentProductionPackages =
                JacocoScopeGate.deriveProductionPackages(sourceDir, basePackage)
            JacocoScopeGate.enforce(
                report.get().asFile, currentProductionPackages, includes, basePackage)
            logger.lifecycle(
                "verifyJacocoScope PASS for $basePackage: ${currentProductionPackages.size} production packages gated and measured")
        }
    }

    val verifyJacocoScopeGateTest = tasks.register("verifyJacocoScopeGateTest") {
        group = "verification"
        description =
            "Negative gate test: proves verifyJacocoScope rejects ungated, zero-line and vacuous scopes"
        val fixtureDir = layout.buildDirectory.dir("jacoco-scope-gate-test")
        mustRunAfter(tasks.named("clean"))
        doLast {
            val dir = fixtureDir.get().asFile
            dir.deleteRecursively()
            dir.mkdirs()
            logger.lifecycle(JacocoScopeGate.negativeGateSelfTest(dir, basePackage))
        }
    }

    tasks.named<JacocoCoverageVerification>("jacocoTestCoverageVerification") {
        dependsOn(tasks.named("jacocoTestReport"), verifyJacocoScope)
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

    tasks.named("check") {
        dependsOn(tasks.named("jacocoTestCoverageVerification"), verifyJacocoScopeGateTest)
    }

    extensions.configure<PitestPluginExtension> {
        junit5PluginVersion.set("1.2.1")
        // Same canonical derived scope as JaCoCo: mutate every production package (root +
        // subpackages) for both modules; failWhenNoMutations keeps the gate non-vacuous.
        targetClasses.set(productionPackages.map { "$it.*" })
        excludedTestClasses.set(listOf("*IntegrationTest", "*OpenApi*Test"))
        mutationThreshold.set(80)
        failWhenNoMutations.set(true)
        outputFormats.set(listOf("HTML", "XML"))
    }

    tasks.named<Jar>("jar") {
        enabled = false
    }

    tasks.named<BootRun>("bootRun") {
        args("--spring.profiles.active=dev")
    }
}
