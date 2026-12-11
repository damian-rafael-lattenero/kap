import dev.detekt.gradle.Detekt
import dev.detekt.gradle.extensions.DetektExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.dokka)
    alias(libs.plugins.maven.publish) apply false
    alias(libs.plugins.binary.compat)
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.versions.plugin)
}

group = "io.github.damian-rafael-lattenero"
version = "6.1.0"

subprojects {
    group = rootProject.group
    version = rootProject.version
}

allprojects {
    repositories {
        mavenCentral()
    }
}

dependencies {
    dokka(project(":kap-core"))
    dokka(project(":kap-resilience"))
    dokka(project(":kap-stream"))
    dokka(project(":kap-arrow"))
}

dokka {
    moduleName.set("KAP")
    dokkaPublications.html {
        outputDirectory.set(layout.projectDirectory.dir("docs/api"))
    }
}

// Root alias so `./gradlew benchmarks` works from the repo root.
tasks.register("benchmarks") {
    group = "verification"
    description = "Runs the JMH benchmark suite (see benchmarks/README for smoke-run flags)."
    dependsOn(":benchmarks:jmh")
}

// ── JVM-only Maven Local publish (JVM consumers, CI included) ───────────────
// `publishToMavenLocal` walks every KMP target (JS, Wasm, four native
// platforms), so a runner without Apple SDKs pays for artifacts no JVM
// consumer resolves. This alias publishes exactly the publications a plain
// JVM build reads: each module's KMP root metadata plus its JVM artifact
// (JVM-only modules publish their single `maven` publication). The task list
// resolves lazily at graph time, after every module's publications exist.
tasks.register("publishJvmToMavenLocal") {
    group = "publishing"
    description = "Publishes every module's JVM artifact and KMP root metadata to Maven Local."
    dependsOn(provider {
        subprojects.flatMap { module ->
            listOf(
                "publishJvmPublicationToMavenLocal",
                "publishKotlinMultiplatformPublicationToMavenLocal",
                "publishMavenPublicationToMavenLocal",
            ).mapNotNull { taskName -> module.tasks.findByName(taskName) }
        }
    })
}

// ── npm transitive pins (Dependabot: kotlin-js-store/yarn.lock) ─────────────
// The Kotlin/JS yarn.lock is generated, never hand-edited: Yarn resolutions
// are the supported lever (YarnRootExtension.resolution), and the Kotlin/JS
// docs regenerate the root package.json from them. Every entry below pins the
// first patched version of a Dependabot advisory; the packages are transitive
// deps of the karma/webpack/engine.io toolchain, not direct dependencies.
rootProject.plugins.withType<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin> {
    rootProject.the<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension>().apply {
        resolution("body-parser", "1.20.9")
        resolution("cross-spawn", "7.1.1")
        resolution("diff", "8.0.3")
        resolution("engine.io", "6.6.13")
        resolution("fast-uri", "3.1.9")
        resolution("follow-redirects", "1.16.2")
        resolution("glob", "14.0.6")
        resolution("minimatch", "11.0.10")
        resolution("qs", "6.16.1")
        resolution("serialize-javascript", "7.1.3")
        resolution("terser", "5.51.3")
        resolution("ws", "8.23.0")
    }
}

// ── Built with the newest LTS, runs on 21+ ──────────────────────────────────
// Every module declares jvmToolchain(25) (the compiler JDK — and, since the
// detekt 2.0 upgrade, the Gradle daemon's JDK too: there is a single JVM in
// the build now). The BYTECODE target stays 21 so the published artifacts keep
// working for JDK 21 consumers, the examples resolve the library variants, and
// the ABI validator keeps reading the class files.
val bytecodeTarget = 21
subprojects {
    tasks.withType<KotlinJvmCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.fromTarget(bytecodeTarget.toString()))
            freeCompilerArgs.add("-Xjdk-release=$bytecodeTarget")
        }
    }
    tasks.withType<JavaCompile>().configureEach { options.release.set(bytecodeTarget) }
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = JavaVersion.toVersion(bytecodeTarget)
            targetCompatibility = JavaVersion.toVersion(bytecodeTarget)
        }
    }
}

// ── Static analysis: detekt on library modules ─────────────────────────────
// Existing findings live in each module's detekt-baseline.xml (tolerated until
// Fase 1 cleanup); any NEW violation fails the build. detekt 2.0 runs its
// analysis in isolated workers on any JDK >= 17 — no daemon-version dance —
// and creates type-resolved tasks per compilation by default, so the old
// custom commonMain TR task is gone.
val detektModules = listOf(
    "kap-core", "kap-resilience", "kap-stream", "kap-arrow", "kap-ktor", "kap-kotest",
    "kap-micrometer", "kap-ksp", "kap-ksp-annotations", "benchmarks",
)

subprojects {
    if (name in detektModules) {
        apply(plugin = "dev.detekt")
        dependencies {
            // the doctrine's own rules (CE-arm, ManualWaitLoop, VolatileRMW) run on
            // kap's own code — the audit 17/11 finding: built+published, never
            // self-applied (fleet audit wave kap-2)
            "detektPlugins"(project(":kap-detekt-rules"))
        }
        val baselineFile = file("detekt-baseline.xml")
        configure<DetektExtension> {
            buildUponDefaultConfig = true
            config.setFrom(files("$rootDir/config/detekt/kap-rules.yml"))
            if (baselineFile.exists()) baseline.set(baselineFile)
            // The type-resolved tasks are not part of the gate: kap's doctrine
            // rules are SYNTACTIC (no type resolution needed, see their KDoc),
            // so the plain + per-SourceSet tasks below cover everything.
            // (alpha.7 removed the compiler plugin and its enableCompilerPlugin
            // switch; full analysis now rides the Kotlin Analysis API.)
            // KMP: analyze common + platform main sources; JVM-only: src/main (+jmh for benchmarks).
            val kotlinDirs = listOf(
                "src/commonMain/kotlin", "src/jsMain/kotlin", "src/wasmJsMain/kotlin",
                "src/nativeMain/kotlin", "src/jvmMain/kotlin", "src/main/kotlin",
                "src/jmh/kotlin",
            ).filter { file(it).exists() }
            source.setFrom(kotlinDirs)
            // Tests are out of scope for now (Fase 1 decides).
        }
        // The extension configures only the plain `detekt` task; the
        // type-resolved per-compilation tasks (detektMain/detektMainJvm) get
        // plugin defaults — without this, the baseline would not reach them
        // (measured 17/11: detektMainJvm failed on the SAME findings the
        // plain pass baselined).
        tasks.withType<Detekt>().configureEach {
            baseline.convention(layout.projectDirectory.file("detekt-baseline.xml"))
            config.convention(files("$rootDir/config/detekt/kap-rules.yml"))
        }
    }
}

// Aggregates every detekt flavour: the plain `detekt` pass (extension sources)
// plus the per-SourceSet tasks detekt 2.0 generates for KMP modules (each
// source set analyzed separately; the doctrine rules are syntactic, so this
// covers everything the type-resolved tasks did). CI gate entry point.
val detektAll = tasks.register("detektAll") {
    group = "verification"
    description = "All detekt checks: plain + per-SourceSet."
    detektModules.forEach { moduleName ->
        val sp = subprojects.find { it.name == moduleName } ?: return@forEach
        sp.tasks.names.forEach { taskName ->
            val isDetekt = taskName == "detekt"
            // Tests stay out of scope for now (Fase 1 decides), as the plain
            // pass always did.
            val isSourceSet = taskName.startsWith("detekt") &&
                taskName.endsWith("SourceSet") &&
                !taskName.contains("Baseline") &&
                !taskName.contains("Test")
            if (isDetekt || isSourceSet) dependsOn("${sp.path}:$taskName")
        }
    }
}

apiValidation {
    ignoredProjects.addAll(listOf("benchmarks", "ecommerce-checkout", "dashboard-aggregator",
        "validated-registration", "resilient-fetcher", "full-stack-order", "ktor-integration", "readme-examples",
        "kap-kotest", "kap-ktor", "kap-micrometer", "kap-ksp-annotations", "kap-ksp", "ksp-demo",
        // JVM-only tooling, not published: its API is the detekt ServiceLoader contract.
        "kap-detekt-rules"))
}
