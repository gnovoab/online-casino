import net.ltgt.gradle.errorprone.errorprone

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

// CVE-2026-118028 (tomcat-embed-core RewriteValve, CRITICAL): fixed in 11.0.29; Boot 4.2.0 manages 11.0.27.
// Remove when the Spring Boot BOM manages >= 11.0.29 (Boot 4.2.1 manages 11.0.30).
extra["tomcat.version"] = "11.0.29"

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
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.boot:spring-boot-micrometer-tracing-opentelemetry")
    implementation("io.micrometer:micrometer-tracing-bridge-otel")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation(libs.springdoc.openapi.starter.webmvc.ui)
    implementation(libs.resilience4j.spring.boot3)
    implementation(libs.jspecify)

    runtimeOnly("org.postgresql:postgresql")

    errorprone(libs.errorprone.core)
    errorprone(libs.nullaway)

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.archunit)
    testImplementation(libs.wiremock.standalone)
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
val gatedPackageIncludes = listOf(
    "com.gnovoab.casino.player.*",
    "com.gnovoab.casino.wallet.*",
    "com.gnovoab.casino.player.compliance",
    "com.gnovoab.casino.shared.security.*",
    "com.gnovoab.casino.shared.security"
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
            if (pattern.endsWith(".*")) {
                Regex(Regex.escape(pattern.removeSuffix(".*")) + "(?:\\..*)?")
            } else {
                Regex(pattern.split(Regex("(?<=[*?])|(?=[*?])")).joinToString("") {
                    when (it) {
                        "*" -> ".*"
                        "?" -> "."
                        else -> Regex.escape(it)
                    }
                })
            }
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
    // ai-task-board#255: 1.22.1 crashes its minions redefining records with annotated components
    // during any mutation run; 1.25.9 fixes that (verified by the #108 trial, zero RUN_ERROR).
    pitestVersion.set("1.25.9")
    junit5PluginVersion.set("1.2.1")
    targetClasses.set(listOf("com.gnovoab.casino.player.*", "com.gnovoab.casino.wallet.*", "com.gnovoab.casino.shared.security.*"))
    excludedTestClasses.set(listOf("*IntegrationTest", "*OpenApi*Test"))
    mutationThreshold.set(80)
    outputFormats.set(listOf("HTML", "XML"))
}

tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    args("--spring.profiles.active=dev")
}
