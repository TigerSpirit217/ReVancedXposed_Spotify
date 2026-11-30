import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import java.util.Random

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.jetbrains.kotlin.plugin.serialization)
    alias(libs.plugins.jetbrains.kotlin.plugin.compose)
}

val gitCommitHashProvider = providers.exec {
    commandLine("git", "rev-parse", "--short", "HEAD")
    workingDir = rootProject.rootDir
}.standardOutput.asText!!

private val isGitHubActions = providers.environmentVariable("GITHUB_ACTIONS").orNull == "true"

private fun genPackageName(seed: Long): String {
    val ALPHA = "abcdefghijklmnopqrstuvwxyz"
    val ALPHADOTS = "$ALPHA....."

    val random = Random(seed)
    val len = 5 + random.nextInt(15)
    val builder = StringBuilder(len)
    var next: Char
    var prev = 0.toChar()
    for (i in 0 until len) {
        next = if (prev == '.' || i == 0 || i == len - 1) {
            ALPHA[random.nextInt(ALPHA.length)]
        } else {
            ALPHADOTS[random.nextInt(ALPHADOTS.length)]
        }
        builder.append(next)
        prev = next
    }
    if (!builder.contains('.')) {
        // Pick a random index and set it as dot
        val idx = random.nextInt(len - 2)
        builder[idx + 1] = '.'
    }
    return builder.toString()
}

android {
    namespace = "io.github.chsbuffer.revancedxposed"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        minSdk = 27
        targetSdk = 37
        if (isGitHubActions) {
            val seed = providers.gradleProperty("PACKAGE_NAME_SEED").orNull?.toLongOrNull()
                ?: error("GitHub Actions requires a numeric PACKAGE_NAME_SEED")
            println("Seed for package name: $seed")
            applicationId = genPackageName(seed)
            versionCode = providers.gradleProperty("VERSION_CODE").orNull?.toIntOrNull()?.takeIf { it > 0 }
                ?: error("GitHub Actions requires a positive VERSION_CODE")
            versionName = providers.exec {
                commandLine("git", "log", "-1", "--format=%cd", "--date=format:%y%m%d")
                workingDir = rootProject.rootDir
            }.standardOutput.asText.get().trim()
        } else {
            val config = rootProject.layout.projectDirectory.file("fixed-build.properties")
            val properties = Properties().apply {
                load(providers.fileContents(config).asText.get().reader())
            }
            fun fixedValue(key: String): String =
                properties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: error("Set $key in fixed-build.properties")

            applicationId = fixedValue("applicationId")
            versionName = fixedValue("versionName")
            versionCode = fixedValue("versionCode").toIntOrNull()?.takeIf { it > 0 }
                ?: error("Set a positive versionCode in fixed-build.properties")
        }
        println("Package name: $applicationId")
        buildConfigField("String", "COMMIT_HASH", "\"${gitCommitHashProvider.get().trim()}\"")
    }
    flavorDimensions += "abi"
    productFlavors {
        create("universal") {
            dimension = "abi"
        }
    }
    packaging.resources {
        merges.add("META-INF/xposed/*")
        excludes.addAll(
            arrayOf(
                "META-INF/**", "**.bin"
            )
        )
    }
    // Both AARs already ship stripped native libraries.
    packaging.jniLibs.keepDebugSymbols.addAll(
        listOf("**/libandroidx.graphics.path.so", "**/libdexkit.so")
    )
    buildFeatures {
        buildConfig = true
        compose = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    lint {
        checkReleaseBuilds = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-Xno-param-assertions",
            "-Xno-receiver-assertions",
            "-Xno-call-assertions"
        )
        jvmTarget = JvmTarget.JVM_17
    }
}
tasks.withType<Test> {
    useJUnitPlatform()
    // Upstream publishes the Android AAR in Maven Central and builds desktop JNI separately.
    systemProperty("java.library.path", layout.projectDirectory.dir("src/test/jniLibs").asFile.absolutePath)
}

dependencies {
    implementation(platform(libs.kotlin.bom))
    implementation(libs.dexkit)
    implementation(libs.flatbuffers.java)
    implementation(libs.annotation)
    implementation(libs.kotlinx.serialization.protobuf)
    implementation(libs.material)
    
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.junit.jupiter.params)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.jadx.core)
    testImplementation(libs.slf4j.simple)
    compileOnly(libs.libxposed)
    implementation(libs.libxposed.service)
    compileOnly(project(":stub"))
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.packaging.resources.excludes.add("kotlin/**")
        if (isGitHubActions) {
            variant.outputs.forEach { output ->
                output.outputFileName.set(output.versionName.zip(output.versionCode) { date, code ->
                    "ReVancedXposedSpotify-$date-$code.apk"
                })
            }
        }
    }
}
