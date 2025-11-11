import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.wait.strategy.HostPortWaitStrategy
import org.testcontainers.postgresql.PostgreSQLContainer
import java.util.UUID

plugins {
    alias(libs.plugins.kotlin)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
    alias(libs.plugins.flyway)
    alias(libs.plugins.jooq.generator)
}

group = "io.peaches"
version = "0.0.1-SNAPSHOT"
description = "gradle-jooq-flyway-codegen"

configurations {
    compileOnly {
        extendsFrom(configurations.annotationProcessor.get())
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(platform(libs.spring.modulith))

    implementation(libs.kotlin.reflect)
    implementation(libs.spring.modulith.core)
    implementation(libs.spring.modulith.jdbc)
    implementation(libs.spring.starter.flyway)
    implementation(libs.spring.starter.jooq)

    testImplementation(libs.kotlin.junit5.test)
    testImplementation(libs.spring.modulith.test)
    testImplementation(libs.spring.starter.flyway.test)
    testImplementation(libs.spring.starter.jooq.test)

    testRuntimeOnly(libs.junit.platform.launcher)

    annotationProcessor(libs.spring.configuration.processor)
    developmentOnly(libs.spring.devtools)
    developmentOnly(libs.spring.docker.compose)
    jooqCodegen(libs.postgres)
}

kotlin {
    jvmToolchain(24)
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}

buildscript {
    dependencies {
        classpath(libs.testcontainers.postgresql)
        classpath(libs.flyway.postgres)
    }
}

// --------------------------------------------------------------
// Testcontainers setup
// --------------------------------------------------------------

tasks.register("tc-start") {
    group = "TestContainer"
    description = "Starts a Postgres container using the project-defined version"
    doLast {
        PostgreSQLContainer("postgres:latest").apply {
            withUsername(UUID.randomUUID().toString())
            withPassword(UUID.randomUUID().toString())
            withDatabaseName("database")
            start()
            waitingFor(HostPortWaitStrategy())
        }.run {
            println("Postgres started: $jdbcUrl - $username - $password - $containerId")

            // See https://documentation.red-gate.com/fd/environments-namespace-277578909.html
            System.setProperty("flyway.url", jdbcUrl)
            System.setProperty("flyway.user", username)
            System.setProperty("flyway.password", password)

            // See https://www.jooq.org/doc/latest/manual/code-generation/codegen-system-properties/
            System.setProperty("jooq.codegen.jdbc.url", jdbcUrl)
            System.setProperty("jooq.codegen.jdbc.username", username)
            System.setProperty("jooq.codegen.jdbc.password", password)
            System.setProperty("jooq.codegen.jdbc.driver", driverClassName)

            System.setProperty("testcontainer.containerid", containerId)
            System.setProperty("testcontainer.imageName", dockerImageName)
        }
    }
}

tasks.register("tc-stop") {
    description = "stop postgres test containers"
    group = "TestContainer"

    doLast {
        val containerId = System.getProperty("testcontainer.containerid")
        val imageName = System.getProperty("testcontainer.imageName")
        println("Stopping testcontainer $containerId - $imageName")

        DockerClientFactory.lazyClient()
            .removeContainerCmd(containerId)
            .withForce(true)
            .exec()
    }
}

// -------------------------------------------------------------
// flyway Codegen
// -------------------------------------------------------------
flyway {
    dependencies { api(libs.postgres) }
    locations = arrayOf("filesystem:src/test/resources/db/migration", "filesystem:src/main/resources/db/migration")
}

// -------------------------------------------------------------
// JOOQ Codegen
// -------------------------------------------------------------

/**
 * Ensure that the jooqCodegen task depends on the tc-start and flywayMigrate tasks.
 * This ensures that the PostgreSQL container is started and the database schema is migrated
 * before jOOQ code generation takes place.
 */
tasks.named("jooqCodegen") {
    dependsOn("tc-start", "flywayMigrate")
    // Ensure flywayMigrate runs after tc-start
    tasks.findByName("flywayMigrate")?.mustRunAfter("tc-start")
    finalizedBy("tc-stop")
}

jooq {
    configuration {
        generator {
            name = "org.jooq.codegen.KotlinGenerator"
            database {
                name = "org.jooq.meta.postgres.PostgresDatabase"
                includes = ".*"
                schemata {
                    schema {
                        inputSchema = "public"
                    }
                }
            }
            generate {
                isKotlinNotNullRecordAttributes = true
                isImplicitJoinPathsAsKotlinProperties = true
                isKotlinSetterJvmNameAnnotationsOnIsPrefix = true
                isPojosAsKotlinDataClasses = true
                isKotlinNotNullPojoAttributes = true
                isKotlinNotNullRecordAttributes = true
                isKotlinNotNullInterfaceAttributes = true
            }
            strategy {
                name = "org.jooq.codegen.DefaultGeneratorStrategy"
            }
            target {
                directory = "src/main/kotlin"
                packageName = "io.peaches.db"
            }
        }
    }
}