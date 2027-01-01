import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
}

// fnOS routes by the installed package ID. The release and an isolated
// installation use the same client with different build-time metadata.
val fnosAppId = providers.gradleProperty("fnosAppId").orElse("ermao-books")
val fnosMetadata = layout.buildDirectory.dir("generated/fnos/commonMain")
val generateFnosMetadata by tasks.registering {
    inputs.property("fnosAppId", fnosAppId)
    outputs.dir(fnosMetadata)
    doLast {
        val id = inputs.properties.getValue("fnosAppId") as String
        require(id.matches(Regex("[a-z][a-z0-9-]*"))) { "Invalid fnosAppId" }
        val file = outputs.files.singleFile.resolve("FnosMetadata.kt")
        file.parentFile.mkdirs()
        file.writeText(
            "package com.ermao.library.shared.modules.servers.domain\n\n" +
                "internal const val FNOS_APP_ID = \"$id\"\n",
        )
    }
}

kotlin {
    android {
        namespace = "com.ermao.library.shared"
        compileSdk = libs.versions.android.compile.sdk.get().toInt()
        minSdk = libs.versions.android.min.sdk.get().toInt()
        withHostTestBuilder {}
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            allWarningsAsErrors.set(true)
        }
    }

    iosArm64()

    targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().configureEach {
        binaries.framework {
            baseName = "ErmaoShared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain { kotlin.srcDir(generateFnosMetadata) }
        commonMain.dependencies {
            implementation(libs.androidx.sqlite.bundled)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.kotlinx.json)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.ktor.client.mock)
        }
        val androidHostTest by getting {
            kotlin.srcDir(
                rootProject.layout.projectDirectory.dir(
                    "test-support/reader-safety-conformance/kotlin",
                ),
            )
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
    }
}

tasks.withType<Test>().configureEach {
    val readerSafetyReport = layout.buildDirectory.file("reports/reader-safety-conformance/kmp.json")
    outputs.file(readerSafetyReport).withPropertyName("readerSafetyReport")
    systemProperty(
        "bookDetailIdentityFixturePath",
        rootProject.file("../../docs/testing/fixtures/book-detail-identity.json").absolutePath,
    )
    systemProperty(
        "readerSafetyFixtureRoot",
        rootProject.layout.projectDirectory.dir(
            "../../packages/reader-contracts/fixtures/reader-safety-v2",
        ).asFile.absolutePath,
    )
    systemProperty(
        "readerSafetyReportPath",
        readerSafetyReport.get().asFile.absolutePath,
    )
    inputs.files(rootProject.fileTree("../../packages/reader-contracts/fixtures") {
        include("comic-*.json")
    }).withPropertyName("readerComicFixtures")
    systemProperty(
        "readerComicSemanticsFixturePath",
        rootProject.layout.projectDirectory.dir(
            "../../packages/reader-contracts/fixtures/comic-reader-semantics-v1.json",
        ).asFile.absolutePath,
    )
    val preferencesFixture = rootProject.file("../../packages/reader-contracts/fixtures/reader-preference-layers-v1.json")
    inputs.file(preferencesFixture)
    inputs.file(preferencesFixture.resolveSibling("reader-device-names-v1.json"))
    systemProperty("readerPreferenceFixturePath", preferencesFixture.absolutePath)
    val notesFixture = rootProject.file("../../packages/reader-contracts/fixtures/reader-annotations-v1.json")
    inputs.file(notesFixture)
    systemProperty("readerNotesFixturePath", notesFixture.absolutePath)
    val outlineFixture = rootProject.file("../../packages/reader-contracts/fixtures/reader-outline-v1.json")
    inputs.file(outlineFixture)
    systemProperty("readerOutlineFixturePath", outlineFixture.absolutePath)
    val pdfFixture = rootProject.file("../../packages/reader-contracts/fixtures/pdf-reader-v1.json")
    inputs.file(pdfFixture)
    systemProperty("readerPdfFixturePath", pdfFixture.absolutePath)
    systemProperty(
        "readerV5FixtureRoot",
        rootProject.layout.projectDirectory.dir(
            "../../packages/reader-contracts/fixtures/reader-v5",
        ).asFile.absolutePath,
    )
}
