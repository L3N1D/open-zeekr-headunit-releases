import groovy.json.JsonSlurper
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    compileSdk = 36
    ndkVersion = "29.0.14206865"
    namespace = "com.lenid.zoh"

    buildFeatures {
        buildConfig = true
        aidl = true // needed for shizuku
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    val catalogDir = rootProject.file("code-modules")
    val envelope = JsonSlurper().parse(catalogDir.resolve("stable-v5.json")) as Map<*, *>
    val payload = Base64.getDecoder().decode(envelope["payload"] as String)
    val publicKey = KeyFactory.getInstance("EC").generatePublic(
        X509EncodedKeySpec(file("src/main/res/raw/module_update_key.der").readBytes()))
    val verifier = Signature.getInstance("SHA256withECDSA")
    verifier.initVerify(publicKey)
    verifier.update(payload)
    check(verifier.verify(Base64.getDecoder().decode(envelope["signature"] as String))) { "Invalid module catalog signature" }
    val catalog = JsonSlurper().parse(payload) as Map<*, *>
    check(catalog["abi"] == 5)
    val modules = catalog["modules"] as Map<*, *>
    val moduleIds = listOf("android-auto", "carplay", "zeekr-integration", "ui", "autokit")
    check(modules.keys == moduleIds.toSet())
    val moduleRevisions = moduleIds.associateWith { id ->
        val entry = modules[id] as Map<*, *>
        val revision = (entry["revision"] as Number).toInt()
        val bytes = catalogDir.resolve("packages/$id/$revision.wasm").readBytes()
        check(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == entry["sha256"]) {
            "Invalid bundled package for $id revision $revision"
        }
        revision
    }
    val copyRootAssets = tasks.register<Sync>("copyRootAssets") {
        from("${project.rootDir}/CHANGELOG.md", "${project.rootDir}/LICENSE")
        from(catalogDir.resolve("packages")) {
            include(moduleRevisions.map { (id, revision) -> "$id/$revision.wasm" })
            into("code-modules")
        }
        into("${project.layout.buildDirectory.get().asFile}/generated/assets/root")
    }

    // Scan available locales at configuration time and store as BuildConfig field
    val resDir = file("src/main/res")
    val availableLocales = resDir.listFiles { file ->
        file.isDirectory && file.name.startsWith("values-") &&
        // Filter out non-language qualifiers (night mode, screen size, etc.)
        !file.name.contains("night") &&
        !file.name.contains("land") &&
        !file.name.contains("port") &&
        !file.name.matches(Regex("values-[whsml]\\d+.*")) &&
        !file.name.matches(Regex("values-v\\d+")) &&
        // Check that it contains strings.xml (actual translation)
        file.resolve("strings.xml").exists()
    }?.map { dir ->
        // Extract locale code from directory name (e.g., "values-es" -> "es", "values-pt-rBR" -> "pt-rBR")
        dir.name.removePrefix("values-")
    }?.sorted() ?: emptyList()

    println("Detected available locales: $availableLocales")

    // Which commit an APK was built from. versionName and versionCode do not move between two
    // candidates of the same fix, so they cannot identify a build; this can. A "-dirty" suffix
    // means the tree had uncommitted changes, which is the other thing worth knowing.
    val gitDescription: String = try {
        fun git(vararg args: String): String {
            val process = ProcessBuilder(listOf("git") + args)
                .directory(rootDir)
                .redirectErrorStream(true)
                .start()
            val text = process.inputStream.bufferedReader().readText().trim()
            return if (process.waitFor() == 0) text else ""
        }
        val sha = git("rev-parse", "--short=12", "HEAD")
        when {
            sha.isEmpty() -> "unknown"
            git("status", "--porcelain").isNotEmpty() -> "$sha-dirty"
            else -> sha
        }
    } catch (e: Exception) {
        "unknown"
    }

    println("Building from commit: $gitDescription")

    androidResources {
        ignoreAssetsPatterns += listOf("offline-mfi", "adi-registration.properties", "*.pk8", "*.p7b")
    }

    sourceSets {
        getByName("main") {
            java.srcDir(rootProject.file("autokit-protocol/src/main/kotlin"))
            assets.srcDirs("${project.layout.buildDirectory.get().asFile}/generated/assets/root")
        }
    }

    tasks.withType<com.android.build.gradle.tasks.MergeSourceSetFolders>().configureEach {
        dependsOn(copyRootAssets)
    }

    tasks.configureEach {
        if (name.contains("lint", ignoreCase = true)) {
            dependsOn(copyRootAssets)
        }
    }

    defaultConfig {
        // Local Zeekr build identity. Keep the visible application label unchanged.
        applicationId = "com.lenid.zoh"
        minSdk = 16
        targetSdk = 36
        versionCode = 145
        versionName = "1.0.23"
        setProperty("archivesBaseName", "${applicationId}_${versionName}")
        testInstrumentationRunner = providers.gradleProperty("headunitTestRunner").orElse("androidx.test.runner.AndroidJUnitRunner").get()
        resourceConfigurations += listOf("en", "ru")
        multiDexEnabled = true
        vectorDrawables.useSupportLibrary = true

        for ((id, revision) in moduleRevisions) {
            val field = "MODULE_REV_" + id.replace('-', '_').uppercase()
            buildConfigField("int", field, revision.toString())
        }

        // Store available locales in BuildConfig for runtime access
        // This is scanned at build time from values-XX directories
        buildConfigField("String", "AVAILABLE_LOCALES", "\"${availableLocales.joinToString(",")}\"")
        buildConfigField("String", "GIT_SHA", "\"$gitDescription\"")
        // Only a board with an OEM-confirmed, dedicated MFi bus may opt in.
        val mfiBus = providers.gradleProperty("zeekrMfiBus").orNull.orEmpty()
        require(mfiBus.isEmpty() || mfiBus.matches(Regex("0|[1-9][0-9]{0,3}"))) {
            "zeekrMfiBus must be a decimal bus number"
        }
        buildConfigField("String", "MFI_BUS", "\"$mfiBus\"")

        // Crash reports use the Sentry-compatible Store API (including Bugsink): "sentry.dsn" in
        // local.properties, so it stays out of the source; empty keeps them on the unit only.
        val sentryDsn = rootProject.file("local.properties").takeIf { it.exists() }?.let { f ->
            Properties().apply { f.inputStream().use { load(it) } }.getProperty("sentry.dsn")
        }.orEmpty()
        buildConfigField("String", "SENTRY_DSN", "\"$sentryDsn\"")

        externalNativeBuild {
            cmake {
                cppFlags("")
            }
        }
        // Zeekr's Snapdragon 8155 runs 64-bit only code here: the other ABIs only made the APK
        // (and every over-the-air update) bigger.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    flavorDimensions.add("distribution")
    productFlavors {
        create("playstore") {
            dimension = "distribution"
            minSdk = 21
        }
        create("github") {
            dimension = "distribution"
            // Default minSdk 16 from defaultConfig is used
        }
    }

    signingConfigs {
        getByName("debug") {
            // Zeekr's firmware runs AOSP test-keys: signed with that platform key, the app holds
            // MANAGE_USB and grants itself USB permission (connection/usb/UsbSelfGrant). The
            // keystore is the AOSP platform.pk8/x509.pem pair, which is public.
            rootProject.file("keys/platform.p12").takeIf { it.exists() }?.let {
                storeFile = it
                storeType = "PKCS12"
                storePassword = "android"
                keyAlias = "platform"
                keyPassword = "android"
            }
            // storeFile = file("../keystore.jkc")
            // storePassword = property("HEADUNIT_KEYSTORE_PASSWORD") as String
            // keyAlias = property("HEADUNIT_KEYSTORE_ALIAS") as String
            // keyPassword = property("HEADUNIT_KEYSTORE_PASSWORD") as String
        }
        create("release") {
            val defaultStoreFile = when {
                rootProject.file("headunit-release-key.jks").exists() -> rootProject.file("headunit-release-key.jks")
                file("../headunit-release-key.jks").exists() -> file("../headunit-release-key.jks")
                else -> null
            }
            if (defaultStoreFile != null) {
                storeFile = defaultStoreFile
            }
            keyAlias = "headunit-revived"

            val keyfile = rootProject.file("key.properties")
            val signingPropsFile = rootProject.file("secrets.properties")

            if (keyfile.exists()) {
                val keyprops = Properties()
                keyprops.load(FileInputStream(keyfile))

                if (keyprops.containsKey("storeFile")) storeFile = file(keyprops.getProperty("storeFile"))
                if (keyprops.containsKey("storePassword")) storePassword = keyprops.getProperty("storePassword")
                if (keyprops.containsKey("keyAlias")) keyAlias = keyprops.getProperty("keyAlias")
                if (keyprops.containsKey("keyPassword")) keyPassword = keyprops.getProperty("keyPassword")
            } else if (signingPropsFile.exists()) {
                val props = Properties()
                props.load(FileInputStream(signingPropsFile))

                storePassword = props.getProperty("HEADUNIT_KEYSTORE_PASSWORD")
                keyPassword = props.getProperty("HEADUNIT_KEY_PASSWORD")
            } else {
                val envStorePass = System.getenv("HEADUNIT_KEYSTORE_PASSWORD") ?: (project.findProperty("HEADUNIT_KEYSTORE_PASSWORD") as? String)
                val envKeyPass = System.getenv("HEADUNIT_KEY_PASSWORD") ?: (project.findProperty("HEADUNIT_KEY_PASSWORD") as? String)
                if (envStorePass != null) storePassword = envStorePass
                if (envKeyPass != null) keyPassword = envKeyPass
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-project.txt"
            )

            val relConfig = signingConfigs.getByName("release")
            if (relConfig.storeFile != null && relConfig.storeFile!!.exists()) {
                signingConfig = relConfig
            }
        }

        getByName("debug") {
            // debugging setup
        }
    }

    packaging {
        resources {
            excludes += "META-INF/DEPENDENCIES"
            excludes += "META-INF/LICENSE"
            excludes += "META-INF/LICENSE.txt"
            excludes += "META-INF/license.txt"
            excludes += "META-INF/NOTICE"
            excludes += "META-INF/NOTICE.txt"
            excludes += "META-INF/notice.txt"
            excludes += "META-INF/ASL2.0"
            excludes += "META-INF/*.kotlin_module"
        }
    }

    lint {
        abortOnError = false
        disable += "PackagedPrivateKey"

        // All three come from androidx.fragment's UnsafeFragmentLifecycleObserverDetector, which
        // walks a Fragment's call graph from its lifecycle methods with no depth limit in 1.6.2,
        // the newest version this module can use (1.7.x, 1.8.x and 1.9.x need minSdk 19, 21 and
        // 23). On HomeFragment that walk does not finish, so lint never produces a report. The
        // first fragment release with a depth cap is 1.9.0 and it also needs minSdk 23, so these
        // stay off while the app keeps minSdk 16. They report nothing today; every Fragment here
        // already passes viewLifecycleOwner.
        disable += "FragmentLiveDataObserve"
        disable += "FragmentBackPressedCallback"
        disable += "FragmentAddMenuProvider"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    applicationVariants.all {
        val variant = this
        variant.outputs
            .map { it as com.android.build.gradle.internal.api.BaseVariantOutputImpl }
            .forEach { output ->
                var outputFileName = "${variant.applicationId}_${variant.versionName}_debug.apk"
                if(variant.buildType.name == "release") {
                    outputFileName = "${variant.applicationId}_${variant.versionName}.apk"
                    output.outputFileName = outputFileName
                }
                output.outputFileName = outputFileName
            }
    }
}

dependencies {
    // Conscrypt (Flavor specific: 2.6.1 for Playstore 16KB alignment; 2.5.3 for Github minSdk 16)
    "playstoreImplementation"("org.conscrypt:conscrypt-android:2.6.1")
    "githubImplementation"("org.conscrypt:conscrypt-android:2.5.3")

    implementation("com.google.protobuf:protobuf-java:3.25.5")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.media:media:1.6.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.android.material:material:1.10.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.startup:startup-runtime:1.1.1")
    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    // ViewModel and LiveData
    implementation("androidx.lifecycle:lifecycle-extensions:2.2.0")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.6.2")

    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("junit:junit:4.13.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.mockito.kotlin:mockito-kotlin:4.1.0")
    // Inline mocks exercise the final Android transport classes on JDK 21.
    testImplementation("org.mockito:mockito-core:5.14.2")

    implementation(project(":contract"))
    implementation(project(":carplay"))

    // Multidex
    implementation("androidx.multidex:multidex:2.0.1")

    // Navigation Component
    implementation("androidx.navigation:navigation-fragment-ktx:2.3.5")
    implementation("androidx.navigation:navigation-ui-ktx:2.3.5")

    // DexMaker for runtime subclassing (Hotspot Fix)
    implementation("com.linkedin.dexmaker:dexmaker:2.28.3")

    // Glide for image/GIF loading (custom loading screen)
    implementation("com.github.bumptech.glide:glide:4.16.0")

    // ZXing for QR Code generation
    implementation("com.google.zxing:core:3.5.3")

    // Shizuku for root / shell access
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.github.topjohnwu.libsu:core:6.0.0")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
    }
}
