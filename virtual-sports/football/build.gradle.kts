import com.diffplug.gradle.spotless.SpotlessExtension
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

    val gatedPackageIncludes =
        // Both modules gate their root bootstrap class plus every production package/subpackage.
        listOf("$basePackage", "$basePackage.*")

    val verifyJacocoScope = tasks.register("verifyJacocoScope") {
        group = "verification"
        description = "Fails if any jacocoTestCoverageVerification include matches no measured lines"
        val report: Provider<RegularFile> =
            tasks.named<JacocoReport>("jacocoTestReport").map {
                it.reports.xml.outputLocation.get()
            }
        val includes = gatedPackageIncludes
        inputs.file(report)
        dependsOn(tasks.named("jacocoTestReport"))
        doLast {
            val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
            factory.setFeature(
                "http://apache.org/xml/features/nonvalidating/load-external-dtd",
                false)
            val root = factory.newDocumentBuilder().parse(report.get().asFile).documentElement
            val totalLines = mutableMapOf<String, Int>()
            val matchedPackageLines = mutableMapOf<String, Int>()
            val modulePackages = mutableListOf<String>()
            val matchers =
                includes.associateWith { pattern ->
                    Regex(
                            pattern
                                .split(Regex("(?<=[*?])|(?=[*?])"))
                                .joinToString("") {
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
                if (name == basePackage || name.startsWith("$basePackage.")) {
                    modulePackages.add(name)
                }
                val counters = pkg.childNodes
                var packageTotal = 0
                for (j in 0 until counters.length) {
                    val node = counters.item(j)
                    if (
                        node is org.w3c.dom.Element &&
                            node.tagName == "counter" &&
                            node.getAttribute("type") == "LINE"
                    ) {
                        packageTotal =
                            node.getAttribute("missed").toInt() +
                                node.getAttribute("covered").toInt()
                        val matched = matchers.filter { it.value.matches(name) }
                        matched.forEach {
                            totalLines.merge(it.key, packageTotal, Int::plus)
                            matchedPackageLines.merge(name, packageTotal, Int::plus)
                        }
                    }
                }
            }
            val empty = includes.filter { (totalLines[it] ?: 0) == 0 }
            check(empty.isEmpty()) {
                "JaCoCo report measures no lines for includes $empty; the coverage gate would be vacuous"
            }
            val zeroLinePackages = matchedPackageLines.filterValues { it == 0 }.keys
            check(zeroLinePackages.isEmpty()) {
                "JaCoCo report measures no lines for gated packages $zeroLinePackages; coverage would be vacuous"
            }
            val ungatedPackages = modulePackages.filter { it !in matchedPackageLines.keys }
            check(ungatedPackages.isEmpty()) {
                "JaCoCo report contains production packages outside gated includes: $ungatedPackages"
            }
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
        dependsOn(tasks.named("jacocoTestCoverageVerification"))
    }

    extensions.configure<PitestPluginExtension> {
        junit5PluginVersion.set("1.2.1")
        // Engine mutates every production package; Sportsbook Slice 1 targets contain real
        // code and both modules enforce non-vacuous mutation gates.
        val pitestTargets =
            if (name == "engine") {
                listOf("$basePackage.*")
            } else {
                listOf(
                    "$basePackage.league.*",
                    "$basePackage.match.*",
                    "$basePackage.odds.*",
                    "$basePackage.outbox.*",
                    "$basePackage.feed.*",
                    "$basePackage.readmodel.*",
                    "$basePackage.quarantine.*",
                    "$basePackage.bet.*",
                    "$basePackage.settlement.*",
                    "$basePackage.walletclient.*",
                    "$basePackage.auth.*",
                    "$basePackage.simulation.*",
                )
            }
        targetClasses.set(pitestTargets)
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
