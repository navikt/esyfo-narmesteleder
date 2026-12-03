import com.adarshr.gradle.testlogger.theme.ThemeType

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ktor)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.flyway)
    alias(libs.plugins.test.logger)
}

group = "no.nav.syfo"
version = "0.0.1"

application {
    mainClass.set("no.nav.syfo.ApplicationKt")
}

repositories {
    mavenCentral()
    maven(url = "https://packages.confluent.io/maven/")
    maven(url = "https://github-package-registry-mirror.gc.nav.no/cached/maven-release")
}

buildscript {
    repositories {
        mavenCentral()
    }
    dependencies {
        classpath(libs.database.flyway.core)
        constraints {
            classpath(libs.jackson2.core)
            classpath(libs.jackson2.databind)
        }
    }
}

dependencies {
    implementation(platform(libs.netty))
    implementation(libs.apache.avro)
    implementation(libs.commons.text)
    implementation(libs.confluent.kafka.avro.serializer) {
        exclude(group = "org.apache.kafka", module = "kafka-clients")
    }
    implementation(libs.esyfo.logger)
    implementation(libs.logback.classic)
    implementation(libs.bundles.ktor.client)
    implementation(libs.bundles.ktor.server)
    implementation(libs.koin.ktor)
    implementation(libs.koin.logger)
    implementation(libs.logstash)
    implementation(libs.jackson.datatype.jsr310)
    implementation(libs.bundles.database)
    implementation(libs.micrometer.prometheus)
    implementation(libs.kafka.clients)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.slf4j)
    implementation(libs.valkey.java)

    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.bundles.kotest)
    testImplementation(libs.mockk)
    testImplementation(libs.koin.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.bundles.testcontainers)
    testImplementation(libs.esyfo.logger.testkit)

    constraints {
        implementation(libs.jackson2.core)
        implementation(libs.jackson2.databind)
        // Jackson 3 comes transitively from logstash-logback-encoder and esyfo-logger-testkit
        implementation(libs.jackson3.core) {
            because("CVE-2026-29062 (GHSA-6v53-7c9g-w56r)")
        }
        implementation(libs.jackson3.databind) {
            because("CVE-2026-54512 (GHSA-j3rv-43j4-c7qm)")
        }
        implementation(libs.lz4.java) {
            because("GHSA-mcr4-qmvw-px4g, GHSA-gm45-99xc-r7wv, GHSA-343h-94h5-c4wr, GHSA-48mj-8f7c-7qfm")
        }
        // Handlebars comes transitively from ktor-server-openapi via swagger-codegen
        implementation(libs.handlebars) {
            because("CVE-2026-55760")
        }
        // Guava comes transitively from jwks-rsa and kafka-schema-registry-client
        implementation(libs.guava) {
            because("CVE-2026-102554")
        }
    }
}
kotlin {
    jvmToolchain(25)
}

val avroSchemasDir = "src/main/avro"
val personhendelseSchema = "$avroSchemasDir/no/nav/person/pdl/leesah/Personhendelse.avsc"
val avroCodeGenerationDir = "build/generated-main-avro-custom-java"
val avroTools = configurations.create("avroTools")

dependencies {
    constraints {
        avroTools(libs.jackson2.core)
        avroTools(libs.jackson2.databind)
    }
    avroTools(libs.apache.avro.tools) {
        exclude(group = "org.apache.avro", module = "trevni-avro")
        exclude(group = "org.apache.avro", module = "trevni-core")
    }
}

val customAvroCodeGeneration = tasks.register<JavaExec>("customAvroCodeGeneration") {
    description = "Generates Java classes from Avro schemas using the Avro tools jar."
    inputs.file(personhendelseSchema)
    outputs.dir(avroCodeGenerationDir)
    classpath = avroTools
    mainClass.set("org.apache.avro.tool.Main")
    args(
        "compile",
        "schema",
        "-encoding",
        "UTF-8",
        "-string",
        "-fieldVisibility",
        "private",
        "-noSetters",
        "$projectDir/$personhendelseSchema",
        "$projectDir/$avroCodeGenerationDir",
    )
}

sourceSets {
    main {
        java {
            srcDir(customAvroCodeGeneration)
        }
    }
}

tasks {
    jar {
        manifest.attributes["Main-Class"] = "no.nav.syfo.ApplicationKt"
    }

    register<JavaExec>("runLocal") {
        group = "application"
        description = "Runs the application locally with fake external clients from the test sources."
        classpath = sourceSets.test.get().runtimeClasspath
        mainClass.set("no.nav.syfo.LocalApplicationKt")
        systemProperty("logback.configurationFile", "logback-local.xml")
    }

    register("printVersion") {
        description = "Prints the current project version."
        doLast {
            println(project.version)
        }
    }
    shadowJar {
        filesMatching("META-INF/services/**") {
            duplicatesStrategy = DuplicatesStrategy.INCLUDE
        }
        mergeServiceFiles()
        archiveFileName.set("app.jar")
        archiveClassifier.set("")
        archiveVersion.set("")
    }

    test {
        useJUnitPlatform()
        inputs.dir("docs/kafka")
            .withPropertyName("kafkaTopicDocs")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        testlogger {
            theme = ThemeType.MOCHA_PARALLEL
            showFullStackTraces = true
            showSimpleNames = true
        }
    }

    named("check") {
        dependsOn("ktlintCheck")
    }
}
