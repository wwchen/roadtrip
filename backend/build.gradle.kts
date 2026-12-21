// roadtrip-backend — Ktor /api/pois service.
//
// jOOQ codegen runs at build time against a Testcontainers Postgres so the
// schema in src/main/resources/db/migration/ is the source of truth, and no
// developer needs Postgres on their host. The generated classes live under
// build/generated/jooq/main and are NOT committed; reproducibility comes
// from pinned versions + the migration files.

import nu.studer.gradle.jooq.JooqEdition
import nu.studer.gradle.jooq.JooqGenerate
import org.flywaydb.core.Flyway
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

buildscript {
    repositories { mavenCentral() }
    dependencies {
        classpath("org.testcontainers:postgresql:1.21.4")
        classpath("org.flywaydb:flyway-core:13.15.0")
        classpath("org.flywaydb:flyway-database-postgresql:13.15.0")
        classpath("org.postgresql:postgresql:42.7.15")
    }
}

plugins {
    application
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("io.ktor.plugin") version "3.6.3"
    id("org.flywaydb.flyway") version "13.15.0"
    id("nu.studer.jooq") version "10.2.1"
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0"
    id("dev.detekt") version "2.0.0-alpha.6"
    // Line/branch coverage. `./gradlew :backend:koverXmlReport` produces the XML the
    // CI job uploads to Codecov.
    id("org.jetbrains.kotlinx.kover") version "0.9.11"
}

ktlint {
    version.set("1.3.1")
    // jOOQ generates Kotlin under build/generated/jooq. Lint user code only.
    filter {
        exclude { it.file.path.contains("/build/generated/") }
    }
}

detekt {
    toolVersion = "2.0.0-alpha.6"
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    buildUponDefaultConfig = false
}

group = "ca.floo.roadtrip"
version = "0.1.0"

application {
    mainClass.set("ca.floo.roadtrip.MainKt")
}

// Idempotent Chromium download for SmokeTest. The Playwright JVM driver
// shells out to `playwright install`, which fetches into ~/Library/Caches
// /ms-playwright (macOS) or ~/.cache/ms-playwright (Linux). Re-running is a
// no-op once the browser is present.
tasks.register<JavaExec>("installPlaywrightBrowsers") {
    group = "verification"
    description = "Download Chromium for the Playwright-driven SmokeTest."
    mainClass.set("com.microsoft.playwright.CLI")
    classpath = sourceSets["smokeTest"].runtimeClasspath
    args = listOf("install", "chromium")
}

// The TypeScript API contract. Both tasks run the same generator over `main`'s
// runtime classpath, so both inherit `main`'s compile — which means generateJooq,
// which means Docker, exactly like :backend:test. They belong in the backend-tests
// CI job and in `make test`; never in gradle-lint, which exists to run without codegen.
val generatedApiTypesFile = rootProject.file("frontend/src/api/generated/api-types.ts")
val apiGenMainClass = "ca.floo.roadtrip.apigen.GenerateApiTypesKt"

tasks.register<JavaExec>("generateApiTypes") {
    group = "build"
    description = "Write frontend/src/api/generated/api-types.ts from the Kotlin @Serializable DTOs."
    mainClass.set(apiGenMainClass)
    classpath = sourceSets["main"].runtimeClasspath
    args(generatedApiTypesFile.absolutePath)
}

tasks.register<JavaExec>("checkApiTypes") {
    group = "verification"
    description = "Fail when the committed api-types.ts no longer matches the Kotlin @Serializable DTOs."
    mainClass.set(apiGenMainClass)
    classpath = sourceSets["main"].runtimeClasspath
    args(generatedApiTypesFile.absolutePath, "--check")
}

// The Kotlin side of the importer differential. Runs the production ETL
// orchestrator over a raw capture tree into whatever database --jdbc-url names,
// so scripts/importer-differential.mjs can diff its rows against the
// TypeScript importer's. Like generateApiTypes it runs over `main`'s runtime
// classpath, so it inherits main's compile — which means generateJooq, which
// means Docker. Never wired into `check`: it needs data/raw and a database.
tasks.register<JavaExec>("importCatalog") {
    group = "application"
    description = "Run the catalog importer into a database (see scripts/importer-differential.mjs)."
    mainClass.set("ca.floo.roadtrip.tools.CatalogImportCliKt")
    classpath = sourceSets["main"].runtimeClasspath
}

// The contract exercise ledger. ContractBodyCheck appends one line per checked
// response; contractLedgerCheck reads the file back and fails when a row with a
// success body was never produced. A JavaExec rather than a second Test task, so
// Kover's instrumented set — and therefore koverVerify's number — does not change.
val contractLedgerFile = layout.buildDirectory.file("contract-ledger/exercised.tsv")
val contractLedgerProperty = "roadtrip.contractLedger"

// The secret registry is authored once at secrets/registry.yaml and copied into
// the jar so SecretsBootstrap can enforce `required_in` at boot. Copied rather
// than duplicated: a second checked-in copy is exactly the drift this whole
// mechanism exists to remove.
tasks.named<ProcessResources>("processResources") {
    from(rootProject.file("secrets/registry.yaml")) {
        rename { "secrets-registry.yaml" }
    }
}

repositories {
    mavenCentral()
}

val ktorVersion = "3.6.3"
val jooqVersion = "3.21.10"
val postgresVersion = "42.7.15"
val flywayVersion = "13.15.0"
val testcontainersVersion = "1.21.4"
val bucket4jVersion = "8.10.1"
val timeshapeVersion = "2026b.29"
val resendVersion = "4.35.0"
val nimbusJoseVersion = "10.11.1"
val junitVersion = "6.1.3"
val koinVersion = "4.2.2"
val playwrightVersion = "1.66.0"
val backendImageName = "roadtrip/backend"
val backendPort = 8765

ktor {
    fatJar {
        archiveFileName.set("roadtrip-backend-${project.version}-all.jar")
    }

    docker {
        jreVersion.set(JavaVersion.toVersion(25))
        localImageName.set(backendImageName)
        imageTag.set(project.version.toString())
        portMappings.set(
            listOf(
                io.ktor.plugin.features.DockerPortMapping(
                    backendPort,
                    backendPort,
                    io.ktor.plugin.features.DockerPortMappingProtocol.TCP,
                ),
            ),
        )
    }
}

// Isolated source set (src/smokeTest/kotlin) for the Playwright-driven
// SmokeTest. It compiles against main output only — not the ~60-class `test`
// source set — so the CI smoke job compiles two classes instead of everything
// just to launch a browser. Declared before `dependencies` so the generated
// smokeTestImplementation / smokeTestRuntimeOnly configurations exist.
sourceSets {
    create("smokeTest") {
        compileClasspath += sourceSets["main"].output
        runtimeClasspath += sourceSets["main"].output
    }
}

dependencies {
    detektPlugins(project(":detekt-rules"))

    implementation("io.ktor:ktor-server-core:$ktorVersion")
    implementation("io.ktor:ktor-server-netty:$ktorVersion")
    implementation("io.ktor:ktor-server-config-yaml:$ktorVersion")
    implementation("io.ktor:ktor-server-content-negotiation:$ktorVersion")
    implementation("io.ktor:ktor-serialization-kotlinx-json:$ktorVersion")
    implementation("io.ktor:ktor-server-call-logging:$ktorVersion")
    implementation("io.ktor:ktor-server-status-pages:$ktorVersion")
    implementation("io.ktor:ktor-server-request-validation:$ktorVersion")
    implementation("io.ktor:ktor-server-compression:$ktorVersion")
    implementation("io.ktor:ktor-server-caching-headers:$ktorVersion")
    implementation("io.ktor:ktor-server-conditional-headers:$ktorVersion")
    // XForwardedHeaders: the caller's address from the proxy in front, for per-caller limits.
    implementation("io.ktor:ktor-server-forwarded-header:$ktorVersion")
    implementation("io.ktor:ktor-server-html-builder:$ktorVersion")
    // SSE for /api/campsite/events stream.
    implementation("io.ktor:ktor-server-sse:$ktorVersion")
    // HttpClient powers AvailabilityClient (rec.gov) and SlackNotifier in the
    // campsite poller.
    implementation("io.ktor:ktor-client-core:$ktorVersion")
    implementation("io.ktor:ktor-client-cio:$ktorVersion")
    implementation("io.ktor:ktor-client-content-negotiation:$ktorVersion")
    implementation("ch.qos.logback:logback-classic:1.6.10")
    // JSON log encoder that emits the fully-formatted message (SLF4J {}
    // placeholders interpolated). Replaces Logback's built-in JsonEncoder,
    // which logged the raw pattern + a separate arguments array. 8.x targets
    // logback 1.5.x / Java 11+.
    implementation("net.logstash.logback:logstash-logback-encoder:8.0")

    // Domain metrics (ca.floo.roadtrip.observability). API only — the OTel Java
    // agent owns the SDK and the OTLP pipeline, and GlobalOpenTelemetry binds to
    // it at runtime, so nothing here configures an exporter. Pinned to the API
    // version the agent embeds: opentelemetry-instrumentation-bom 2.33.1
    // (OTEL_JAVAAGENT_VERSION in the Dockerfile) imports opentelemetry-bom
    // 1.67.0. Bump both together.
    implementation("io.opentelemetry:opentelemetry-api:1.69.1")

    // Self-documenting /api/docs at runtime from Ktor's routing tree.
    implementation("io.ktor:ktor-server-swagger:$ktorVersion")
    implementation("io.ktor:ktor-server-routing-openapi:$ktorVersion")

    implementation("org.jooq:jooq:$jooqVersion")
    implementation("com.zaxxer:HikariCP:6.1.0")
    implementation("org.postgresql:postgresql:$postgresVersion")
    implementation("org.flywaydb:flyway-core:$flywayVersion")
    implementation("org.flywaydb:flyway-database-postgresql:$flywayVersion")

    // Durable, Postgres-backed per-vendor token bucket (the fetch governor).
    // Verified against Maven Central: bucket4j-core 8.10.1 provides the
    // BucketConfiguration/BandwidthBuilder + distributed proxy API;
    // bucket4j-postgresql 8.10.1 provides PostgreSQLSelectForUpdateBasedProxyManager.
    implementation("com.bucket4j:bucket4j-core:$bucket4jVersion")
    implementation("com.bucket4j:bucket4j-postgresql:$bucket4jVersion")

    // JOSE primitives for OIDC ID-token verification (JWKS parsing, RS256
    // signature checks). Vendor-neutral: the auth layer speaks plain OIDC, so
    // no identity-provider SDK is on the classpath.
    implementation("com.nimbusds:nimbus-jose-jwt:$nimbusJoseVersion")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-slf4j:1.11.0")
    // YAML reader for the POI registry resource.
    implementation("com.charleskorn.kaml:kaml:0.79.0")
    // Coordinate -> IANA ZoneId lookup from timezone-boundary-builder data.
    implementation("net.iakovlev:timeshape:$timeshapeVersion")
    // Transactional email delivery for availability watch alerts.
    implementation("com.resend:resend-java:$resendVersion")

    implementation("io.insert-koin:koin-ktor:$koinVersion")
    implementation("io.insert-koin:koin-core:$koinVersion")
    implementation("io.insert-koin:koin-logger-slf4j:$koinVersion")

    jooqGenerator("org.postgresql:postgresql:$postgresVersion")
    jooqGenerator("org.testcontainers:postgresql:$testcontainersVersion")

    testImplementation(kotlin("test"))
    // Virtual time, so timeout and deadline tests run in no real time and cannot race a slow runner.
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    // In-memory metric reader, so OtelRoadtripMetricsTest can assert the exact
    // instrument names and attributes the dashboards and alert rules query.
    testImplementation("io.opentelemetry:opentelemetry-sdk-metrics:1.69.1")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing:1.69.1")
    testImplementation("io.ktor:ktor-server-test-host:$ktorVersion")
    testImplementation("io.ktor:ktor-client-cio:$ktorVersion")
    // MockEngine lets SlackNotifier / AvailabilityClient tests assert request
    // shape without hitting the network.
    testImplementation("io.ktor:ktor-client-mock:$ktorVersion")
    testImplementation("org.testcontainers:postgresql:$testcontainersVersion")
    testImplementation("org.testcontainers:junit-jupiter:$testcontainersVersion")
    testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
    testImplementation("io.insert-koin:koin-test:$koinVersion")
    testImplementation("io.insert-koin:koin-test-junit5:$koinVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // Playwright-driven SmokeTest lives in its own `smokeTest` source set (see
    // below), so the main `test` compile + classpath stay free of Playwright
    // and the CI smoke job compiles two classes instead of the whole suite.
    "smokeTestImplementation"(kotlin("test"))
    "smokeTestImplementation"("org.junit.jupiter:junit-jupiter:$junitVersion")
    "smokeTestImplementation"("com.microsoft.playwright:playwright:$playwrightVersion")
    "smokeTestRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(25)
}

jooq {
    version.set(jooqVersion)
    edition.set(JooqEdition.OSS)

    configurations {
        create("main") {
            // true = compileKotlin depends on generateJooq, so a clean build
            // (CI, fresh clone) regenerates the classes from the Flyway
            // migrations. The codegen task already declares the migration
            // files as inputs, so Gradle skips it when nothing changed.
            generateSchemaSourceOnCompilation.set(true)
            jooqConfiguration.apply {
                logging = org.jooq.meta.jaxb.Logging.WARN
                jdbc.apply {
                    driver = "org.postgresql.Driver"
                }
                generator.apply {
                    name = "org.jooq.codegen.KotlinGenerator"
                    database.apply {
                        name = "org.jooq.meta.postgres.PostgresDatabase"
                        inputSchema = "public"
                        // PostGIS extension adds dozens of objects to public; include
                        // only roadtrip-owned schema objects so generated code stays
                        // focused and clean builds do not emit PostGIS routine wrappers.
                        includes =
                            listOf(
                                "alerts",
                                "api_cache",
                                "app_user",
                                "availability",
                                "availability_fetch_call",
                                "availability_poller",
                                "availability_run",
                                "availability_status",
                                "availability_watch",
                                "availability_watch_poller",
                                "availability_watch_target",
                                "booking_provider",
                                "campground_vendor_refs",
                                "campgrounds",
                                "campsite_vendor_refs",
                                "campsites",
                                "governing_body",
                                "import_runs",
                                "ingest_runs",
                                "matches",
                                "planet_fitness_locations",
                                "poi_campgrounds",
                                "poi_planet_fitness_locations",
                                "poi_tesla_superchargers",
                                "pois",
                                "reservable_availability_log",
                                "reservable_availability_monitors",
                                "schedules",
                                "settings",
                                "tesla_superchargers",
                                "user_booking_credentials",
                                "user_identity",
                                "user_role",
                                "user_session",
                                "user_settings",
                                "vendor_refs",
                            ).joinToString("|")
                        excludes = "spatial_ref_sys|geometry_columns|geography_columns|" +
                            "raster_columns|raster_overviews|flyway_schema_history"
                    }
                    generate.apply {
                        isDeprecated = false
                        isRoutines = false
                        isRecords = true
                        isImmutablePojos = false
                        isFluentSetters = true
                    }
                    target.apply {
                        packageName = "ca.floo.roadtrip.db.generated"
                        directory = "${project.layout.buildDirectory.get().asFile}/generated/jooq/main"
                    }
                }
            }
        }
    }
}

// Ephemeral Postgres + Flyway migrate before codegen reads the schema.
// doFirst mutates jdbc once Testcontainers has a real port; doLast tears it down.
val jooqContainerKey = "jooqPgContainer"
val migrationDir = layout.projectDirectory.dir("src/main/resources/db/migration")
val migrationDirPath = migrationDir.asFile.absolutePath

// Mirrors flywayFor in Db.kt (the third site is the `flyway {}` block below):
// a transactional lock leaves Flyway's own connection idle-in-transaction, and V61's
// CREATE INDEX CONCURRENTLY then waits on that virtualxid forever.
val flywaySessionLockKey = "postgresql.transactional.lock"

tasks.named<JooqGenerate>("generateJooq") {
    inputs.files(fileTree(migrationDir.asFile))

    doFirst {
        // Docker Desktop 29+ requires API version >=1.44; older docker-java defaults
        // to 1.32 and the daemon's docker-cli.sock returns sanitized info that
        // can't be parsed. Pin the API version before any Testcontainers call.
        System.setProperty("api.version", "1.44")

        // postgis/postgis is a postgres derivative; Testcontainers won't auto-detect
        // wait-for-readiness without the explicit compatibility hint.
        val image = DockerImageName.parse("postgis/postgis:18-3.6").asCompatibleSubstituteFor("postgres")
        val container =
            PostgreSQLContainer<Nothing>(image).apply {
                withDatabaseName("roadtrip_codegen")
                withUsername("codegen")
                withPassword("codegen")
            }
        container.start()
        project.extra.set(jooqContainerKey, container)

        Flyway
            .configure()
            .dataSource(container.jdbcUrl, container.username, container.password)
            .locations("filesystem:$migrationDirPath")
            .apply { getConfigurationExtension(PostgreSQLConfigurationExtension::class.java).isTransactionalLock = false }
            .load()
            .migrate()

        val cfg = jooq.configurations.getByName("main").jooqConfiguration
        cfg.jdbc.url = container.jdbcUrl
        cfg.jdbc.user = container.username
        cfg.jdbc.password = container.password
    }

    doLast {
        @Suppress("UNCHECKED_CAST")
        val container = project.extra.get(jooqContainerKey) as? PostgreSQLContainer<*>
        container?.stop()
    }
}

flyway {
    url = (project.findProperty("flyway.url") as String?)
        ?: "jdbc:postgresql://localhost:5432/roadtrip"
    user = (project.findProperty("flyway.user") as String?) ?: "roadtrip"
    password = (project.findProperty("flyway.password") as String?) ?: "roadtrip"
    locations = arrayOf("filesystem:$migrationDirPath")
    // Third of the three session-lock sites (Db.kt and generateJooq above are the
    // others); the plugin prefixes every pluginConfiguration key with `flyway.` itself.
    pluginConfiguration = mapOf(flywaySessionLockKey to "false")
}

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    // Ktor's buildFatJar delegates to its Shadow-backed jar task. Flyway and
    // other ServiceLoader libraries need merged META-INF/services entries, or
    // the last dependency wins and runtime migration parsing can break.
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
}

// Exclude generated jOOQ classes and application entrypoints/composition from
// coverage so the number reflects code we actually own + can test.
kover {
    reports {
        filters {
            excludes {
                packages("ca.floo.roadtrip.db.generated", "ca.floo.roadtrip.db.generated.*")
                // Only classes that actually exist belong here. An exclude for
                // a deleted class filters nothing while making the measured
                // number look deliberately scoped, so the floor below ends up
                // set against a filter set nobody has re-read in months.
                classes(
                    "ca.floo.roadtrip.MainKt",
                    "ca.floo.roadtrip.RoadtripRoutingKt*",
                    // Build tooling, not served code: the generator's logic is covered by
                    // ApiTypeGeneratorTest; only this argv-and-exit wrapper is not.
                    "ca.floo.roadtrip.apigen.GenerateApiTypesKt",
                )
            }
        }
        // Keep this floor slightly below measured line coverage so it catches
        // real drift without making every small cleanup PR a coverage chore.
        // Measured 75.87% line coverage (11146/14690) over the filter set
        // above; 74 leaves ~2pp of headroom. The previous 45 was measured
        // against a filter list naming classes that had since been deleted,
        // so it had drifted 30pp below reality and gated nothing.
        verify {
            rule {
                minBound(74)
            }
        }
    }
}

// koverVerify is invoked explicitly by the backend-tests CI step
// (`./gradlew :backend:test :backend:koverXmlReport :backend:koverVerify`). It is NOT a finalizer of
// `test` because the smoke CI job runs only Playwright suites with no
// instrumented coverage, which would (correctly) report 0% and fail the
// floor — but that's a meaningless signal there.

tasks.test {
    useJUnitPlatform()
    testLogging {
        events(TestLogEvent.PASSED, TestLogEvent.FAILED, TestLogEvent.SKIPPED)
        exceptionFormat = TestExceptionFormat.FULL
        showStandardStreams = false
    }
    // Headroom for the parallel test workers (classes run concurrently in one
    // JVM — see src/test/resources/junit-platform.properties).
    maxHeapSize = "4g"
    systemProperty(contractLedgerProperty, contractLedgerFile.get().asFile.absolutePath)
    // The ledger is this task's output: Gradle then stores and restores it with the
    // task's cached outputs, so UP-TO-DATE and FROM-CACHE both imply it is present
    // and current, and deleting it correctly forces a re-run.
    outputs.file(contractLedgerFile)
    // One JVM, so one file; cleared here rather than by the plugin, which has no
    // notion of when a run begins.
    doFirst { delete(contractLedgerFile) }
    finalizedBy("contractLedgerCheck")
}

tasks.register<JavaExec>("contractLedgerCheck") {
    group = "verification"
    description = "Fail when a contract row's success body was never produced by a route test."
    mainClass.set("ca.floo.roadtrip.route.ContractLedgerCheckKt")
    classpath = sourceSets["test"].runtimeClasspath
    args(contractLedgerFile.get().asFile.absolutePath)
    mustRunAfter(tasks.test)
    // Finalizers run even when the finalized task fails; the test failure is the
    // message that matters, so do not add a second one. An up-to-date :backend:test
    // is not skipped here — its ledger is on disk and still gets verified.
    onlyIf {
        val testState = tasks.test.get().state
        // Typed local: Gradle's TaskState.getFailure() carries no nullability, so an
        // untyped read makes `== null` look dead to the compiler.
        val testFailure: Throwable? = testState.failure
        testFailure == null
    }
}

tasks.named("check") { dependsOn("contractLedgerCheck") }

// Playwright-driven end-to-end smoke against an already-running backend. Opt-in
// (not wired into `check`) — it needs QA_BASE_URL pointing at a live server, and
// runs the small `smokeTest` source set rather than the full `test` suite.
val smokeTest by tasks.registering(Test::class) {
    group = "verification"
    description = "Playwright smoke test against a running backend (set QA_BASE_URL)."
    testClassesDirs = sourceSets["smokeTest"].output.classesDirs
    classpath = sourceSets["smokeTest"].runtimeClasspath
    useJUnitPlatform()
    shouldRunAfter(tasks.test)
    testLogging {
        events(TestLogEvent.PASSED, TestLogEvent.FAILED, TestLogEvent.SKIPPED)
        exceptionFormat = TestExceptionFormat.FULL
        showStandardStreams = false
    }
    // Pass through QA_BASE_URL so SmokeTest's @EnabledIfEnvironmentVariable sees
    // it inside the Gradle test worker JVM; without this Gradle scrubs env vars
    // and the test silently skips.
    System.getenv("QA_BASE_URL")?.let { environment("QA_BASE_URL", it) }
    // Playwright's JSON reader thread parses large evaluate()/page-event
    // payloads in the worker JVM; default 512m OOMs once the map state grows.
    maxHeapSize = "4g"
}
