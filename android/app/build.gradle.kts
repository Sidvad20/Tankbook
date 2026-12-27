import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import javax.inject.Inject

plugins {
    id("com.android.application")
}

/** Copies the Tankbook web app from the repository root into the APK's assets, under web/. */
abstract class BundleTankbook @Inject constructor(private val fs: FileSystemOperations) : DefaultTask() {
    @get:Internal
    abstract val webRoot: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val webFiles get() = webRoot.asFileTree.matching { include(*WEB_FILES) }

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    private companion object {
        val WEB_FILES = arrayOf("index.html", "gdrive.js", "manifest.webmanifest", "*.png", "ocr/**")
    }

    @TaskAction
    fun copy() {
        fs.sync {
            from(webRoot) { include(*WEB_FILES) }
            into(outputDir.dir("web"))
        }
    }
}

val bundleTankbook = tasks.register<BundleTankbook>("bundleTankbook") {
    webRoot.set(rootProject.layout.projectDirectory.dir(".."))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(bundleTankbook, BundleTankbook::outputDir)
    }
}

android {
    namespace = "com.tankbook.car"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.tankbook.car"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The signing key is not in git: CI writes it from the KEYSTORE_BASE64 secret. Without it the APK gets a
    // throwaway key, and the next build can't be installed over it.
    val keystore = rootProject.file("keystore/tankbook.jks")
    val keystorePassword = System.getenv("KEYSTORE_PASSWORD")?.takeIf { it.isNotEmpty() }
    val haveKey = keystore.exists() && keystorePassword != null

    signingConfigs {
        if (haveKey) create("tankbook") {
            storeFile = keystore
            storePassword = keystorePassword
            keyAlias = "tankbook"
            keyPassword = keystorePassword
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName(if (haveKey) "tankbook" else "debug")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.webkit:webkit:1.18.0")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
