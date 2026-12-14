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
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.jacocoTestReport)
    violationRules {
        rule {
            element = "PACKAGE"
            includes = listOf(
                "com.gnovoab.casino.player.*",
                "com.gnovoab.casino.wallet.*",
                "com.gnovoab.casino.player.compliance.*"
            )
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

// Guards against a vacuous coverage gate: the verification rule above silently passes when its
// include patterns match no classes, so assert the report really contains code in every
// package the gate is meant to measure.
val verifyJacocoScope = tasks.register("verifyJacocoScope") {
    val report = layout.buildDirectory.file("reports/jacoco/test/jacocoTestReport.xml")
    val requiredPackagePrefixes = listOf(
        "com/gnovoab/casino/player/",
        "com/gnovoab/casino/wallet/",
        "com/gnovoab/casino/player/compliance"
    )
    inputs.file(report)
    dependsOn(tasks.jacocoTestReport)
    doLast {
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        val root = factory.newDocumentBuilder().parse(report.get().asFile).documentElement
        val coveredLines = mutableMapOf<String, Int>()
        val packages = root.getElementsByTagName("package")
        for (i in 0 until packages.length) {
            val pkg = packages.item(i) as org.w3c.dom.Element
            val name = pkg.getAttribute("name")
            val counters = pkg.childNodes
            for (j in 0 until counters.length) {
                val node = counters.item(j)
                if (node is org.w3c.dom.Element && node.tagName == "counter" && node.getAttribute("type") == "LINE") {
                    val total = node.getAttribute("missed").toInt() + node.getAttribute("covered").toInt()
                    requiredPackagePrefixes.filter { name.startsWith(it) }
                        .forEach { coveredLines.merge(it, total, Int::plus) }
                }
            }
        }
        val empty = requiredPackagePrefixes.filter { (coveredLines[it] ?: 0) == 0 }
        check(empty.isEmpty()) {
            "JaCoCo report measures no lines under $empty; the coverage gate would be vacuous"
        }
    }
}

tasks.jacocoTestCoverageVerification {
    dependsOn(verifyJacocoScope)
}

tasks.check {
    dependsOn(tasks.jacocoTestCoverageVerification)
}

pitest {
    junit5PluginVersion.set("1.2.1")
    targetClasses.set(listOf("com.gnovoab.casino.player.*", "com.gnovoab.casino.wallet.*"))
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
