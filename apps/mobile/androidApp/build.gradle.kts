import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.ermao.library"
    compileSdk = libs.versions.android.compile.sdk.get().toInt()

    defaultConfig {
        applicationId = "com.ermao.library"
        minSdk = libs.versions.android.min.sdk.get().toInt()
        targetSdk = libs.versions.android.target.sdk.get().toInt()
        versionCode = 30
        versionName = "1.10.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        localeFilters += setOf("en", "zh-rCN")
    }

    // Account language changes must work offline, including before the Activity restarts.
    bundle.language.enableSplit = false

    buildTypes {
        create("showcase") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".showcase"
            versionNameSuffix = "-showcase"
            matchingFallbacks += "debug"
        }
        create("beta") {
            initWith(getByName("release"))
            applicationIdSuffix = ".beta"
            val buildNumber = providers.gradleProperty("betaBuildNumber").orElse("1").get().toInt()
            require(buildNumber in 1..2_099_899_999) { "Invalid betaBuildNumber" }
            versionNameSuffix = "-beta.$buildNumber"
            isDebuggable = false
            ndk.abiFilters += listOf("arm64-v8a", "x86_64")
            signingConfig = null // CI signs the verified artifact with the persistent beta key.
            matchingFallbacks += "release"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    sourceSets.named("main") {
        kotlin.directories.add(
            rootProject.layout.buildDirectory.dir("generated/design-tokens/kotlin").get().asFile.absolutePath,
        )
        res.directories.add(
            rootProject.layout.buildDirectory.dir("generated/design-tokens/android").get().asFile.absolutePath,
        )
        res.directories.add(layout.buildDirectory.dir("generated/brand-res").get().asFile.absolutePath)
        assets.directories.add(layout.buildDirectory.dir("generated/reader-assets").get().asFile.absolutePath)
    }

    sourceSets.named("beta") {
        kotlin.directories.add("src/release/kotlin")
    }

    sourceSets.named("showcase") {
        // Use the offline fixture adapter, never the development login defaults.
        kotlin.directories.add("src/debug/kotlin/com/ermao/library/visual")
        kotlin.directories.add("src/release/kotlin")
    }

    sourceSets.named("test") {
        resources.directories.add(
            rootProject.layout.projectDirectory.dir("../../packages/reader-contracts/fixtures").asFile.absolutePath,
        )
    }

    sourceSets.named("androidTest") {
        if (providers.gradleProperty("enableReleaseLiveProbe").orNull == "true") {
            kotlin.directories.add(
                rootProject.layout.projectDirectory.dir(
                    "test-support/release-live/androidTest",
                ).asFile.absolutePath,
            )
        }
        kotlin.directories.add(
            rootProject.layout.projectDirectory.dir(
                "test-support/reader-safety-conformance/kotlin",
            ).asFile.absolutePath,
        )
        assets.directories.add(layout.buildDirectory.dir("generated/reader-test-assets").get().asFile.absolutePath)
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
        )
    }

    testOptions {
        animationsDisabled = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
    }
}

androidComponents {
    onVariants(selector().withBuildType("beta")) { variant ->
        val buildNumber = providers.gradleProperty("betaBuildNumber").orElse("1").map(String::toInt)
        variant.outputs.forEach { output ->
            output.versionCode.set(buildNumber.map { 100_000 + it })
        }
    }
}

val testHostOsName = System.getProperty("os.name")
val testHostArchitecture = System.getProperty("os.arch")
val testHostOsNameLowercase = testHostOsName.lowercase()
val testHostArchitectureLowercase = testHostArchitecture.lowercase()
val testHostIsX86_64 = testHostArchitectureLowercase in setOf("amd64", "x86_64")
val hostJniPlatformForTests = when {
    testHostOsNameLowercase.contains("windows") && testHostIsX86_64 -> "windows-x86_64"
    testHostOsNameLowercase.contains("linux") && testHostIsX86_64 -> "linux-x86_64"
    else -> "unsupported"
}
val hostJniLibraryDirectory = rootProject.projectDir.resolve("chapterCore/build/host-jni/$hostJniPlatformForTests")

tasks.withType<Test>().configureEach {
    if (name == "testDebugUnitTest") {
        dependsOn(":chapterCore:buildHostJni")
        systemProperty("java.library.path", hostJniLibraryDirectory.absolutePath)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

val syncBrandAsset by tasks.registering(Sync::class) {
    val brandSource = rootProject.layout.projectDirectory.file("../web/public/brand/ermao-library-app-icon-v1.png")
    into(layout.buildDirectory.dir("generated/brand-res"))
    from(rootProject.layout.projectDirectory.file("../web/public/images/reader-quote-art-v1.jpg")) {
        into("drawable-nodpi")
        rename { "reader_quote_art.jpg" }
    }
    from(brandSource) {
        into("drawable-nodpi")
        rename { "ermao_library_brand.png" }
    }
}

val syncReaderAssets by tasks.registering(Sync::class) {
    from(rootProject.layout.projectDirectory.dir("../web/public/fonts/reader/android-legacy"))
    into(layout.buildDirectory.dir("generated/reader-assets/fonts/reader"))
}

val syncReaderTestAssets by tasks.registering(Sync::class) {
    from(rootProject.layout.projectDirectory.file("../../packages/reader-contracts/fixtures/txt-decoding-v2.json"))
    from(rootProject.layout.projectDirectory.dir("../../packages/reader-contracts/fixtures/comic-containers")) {
        into("comic-containers")
    }
    for (format in listOf("epub", "mobi", "comics", "pdf")) {
        from(rootProject.layout.projectDirectory.dir("../../test-data/library/$format")) {
            // Corpus documentation is not a runtime asset and has duplicate names.
            exclude("CORPUS.md")
        }
    }
    from(rootProject.layout.projectDirectory.dir("../../test-data/library/fb2")) {
        into("fb2")
    }
    from(
        rootProject.layout.projectDirectory.dir(
            "../../packages/reader-contracts/fixtures/reader-safety-v2",
        ),
    ) {
        into("reader-safety-conformance")
    }
    into(layout.buildDirectory.dir("generated/reader-test-assets"))
}

tasks.named("preBuild") {
    dependsOn(rootProject.tasks.named("generateDesignTokens"))
    dependsOn(syncBrandAsset)
    dependsOn(syncReaderAssets)
    dependsOn(syncReaderTestAssets)
}

dependencies {
    implementation(libs.avif.coder)
    implementation(libs.mlkit.latin)
    implementation(libs.mlkit.chinese)
    implementation(libs.mlkit.japanese)
    implementation(libs.mlkit.korean)
    implementation(libs.mlkit.translate)
    implementation(libs.kotlinx.coroutines.gms)
    implementation(libs.zxing.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.androidx.exifinterface)
    implementation(project(":shared"))
    implementation(project(":mobiCore"))
    implementation(project(":archiveCore"))
    implementation(project(":chapterCore"))
    implementation(project(":pdfiumNative"))

    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.adaptive.navigation.suite)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.commons.compress)
    implementation(libs.jsoup)
    implementation(libs.readium.shared)
    implementation(libs.readium.streamer)
    implementation(libs.readium.navigator)
    implementation(libs.readium.navigator.media.tts)
    implementation(libs.readium.adapter.pdfium)

    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.junit4)
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(libs.androidx.test.junit.ktx)
    androidTestImplementation(libs.androidx.test.runner)
}
