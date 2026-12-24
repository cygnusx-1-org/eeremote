import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuiltArtifactsLoader
import com.android.build.api.variant.FilterConfiguration
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    // AGP 9 provides built-in Kotlin, so the standalone kotlin-android plugin is not applied.
    alias(libs.plugins.kotlin.compose)
}

/*
 * Release signing: keystore.properties at the repository root (git ignores it) with storeFile
 * (relative to the root), storePassword, keyAlias and keyPassword. Without it, release builds are
 * signed with the debug key.
 */
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val hasReleaseKey = !keystoreProperties.isEmpty

/*
 * One APK per ABI plus a universal one, as QLauncher builds them. x86_64 is for the emulators: those
 * of phones don't run 32-bit code anymore. The universal APK holds the two ARM ABIs only
 * (ndk.abiFilters below).
 */
val splitAbis = listOf("armeabi-v7a", "arm64-v8a", "x86_64")

android {
    namespace = "org.cygnusx1.eeremote"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "org.cygnusx1.eeremote"
        minSdk = 24
        // 37 would need the ACCESS_LOCAL_NETWORK permission, asked at run time, to reach the TV at all
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        // The content of the universal APK
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include(*splitAbis.toTypedArray())
            isUniversalApk = true
        }
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName(if (hasReleaseKey) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // The stand-in TV the tests talk to, which also runs on its own (see its class comment)
    sourceSets.getByName("test").java.srcDir(rootProject.file("tools/faketv"))

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}

/**
 * Copies the release APKs to `build/outputs/release/EERemote_<versionName>_<abi>.apk` (`universal` for the one with both ARM
 * ABIs), as QLauncher does with its own.
 */
abstract class ReleaseApkTask : DefaultTask() {
    @get:InputFiles
    abstract val apkFolder: DirectoryProperty

    @get:Internal
    abstract val loader: Property<BuiltArtifactsLoader>

    @get:Input
    abstract val versionName: Property<String>

    @get:Internal
    abstract val outputDir: DirectoryProperty

    /** Every copy by name, so the older versions' APKs in [outputDir] are never treated as outputs. */
    @get:OutputFiles
    abstract val apks: ConfigurableFileCollection

    @TaskAction
    fun copy() {
        val built = loader.get().load(apkFolder.get()) ?: throw GradleException("No release APK in ${apkFolder.get()}")
        val expected = apks.files
        val copied = built.elements.map { element ->
            val abi = element.filters.singleOrNull { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier ?: "universal"
            val target = outputDir.file("EERemote_${versionName.get()}_$abi.apk").get().asFile
            if (target !in expected) throw GradleException("Unexpected release APK for $abi: ${element.outputFile}")
            File(element.outputFile).copyTo(target, overwrite = true)
        }
        if (copied.toSet() != expected) throw GradleException("Release APKs missing: ${(expected - copied.toSet()).joinToString()}")
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val version = android.defaultConfig.versionName!!
        val dir = layout.buildDirectory.dir("outputs/release")
        val releaseApk = tasks.register<ReleaseApkTask>("releaseApk") {
            group = "build"
            description = "Copies the release APKs to build/outputs/release/EERemote_${version}_<abi>.apk."
            apkFolder.set(variant.artifacts.get(SingleArtifact.APK))
            loader.set(variant.artifacts.getBuiltArtifactsLoader())
            versionName.set(version)
            outputDir.set(dir)
            apks.from((splitAbis + "universal").map { abi -> dir.map { it.file("EERemote_${version}_$abi.apk") } })
        }
        tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(releaseApk) }
    }
}
