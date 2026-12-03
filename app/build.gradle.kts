plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val poiVersion = "5.5.1"
val desktopPoiCore by configurations.creating { isTransitive = false }
val androidPoiCore by tasks.registering(Jar::class) {
    archiveBaseName.set("poi-core-android")
    archiveVersion.set(poiVersion)
    inputs.files(desktopPoiCore)
    from(desktopPoiCore.elements.map { zipTree(it.single().asFile) })
    // HWPF reads from an InputStream. Drop the unused desktop-only mmap cleaner,
    // whose MethodHandle.invoke prevents D8 from targeting Android 7.
    exclude("org/apache/poi/poifs/nio/CleanerUtil*.class")
}

android {
    namespace = "com.wltechblog.teleprompter"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.wltechblog.teleprompter.cn"
        ndk { abiFilters += "arm64-v8a" }
        minSdk = 24
        targetSdk = 33
        versionCode = 3
        versionName = "1.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
    packaging {
        resources.merges += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES")
    }
    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation(files("libs/mtlab/mtai-interface.jar"))
    implementation("androidx.core:core-ktx:1.10.1")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.9.0")

    // CameraX
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("androidx.camera:camera-video:1.3.4")

    // On-device face tracking for the shared CameraX preview/recording effect.
    implementation("com.google.mediapipe:tasks-vision:0.10.32")

    // Offline import: binary Word, PDFs with a text layer, Markdown and HTML.
    desktopPoiCore("org.apache.poi:poi:$poiVersion")
    implementation(files(androidPoiCore))
    implementation("org.apache.poi:poi-scratchpad:$poiVersion") {
        exclude(group = "org.apache.poi", module = "poi")
    }
    // Additional runtime libraries from the upstream POI core POM.
    implementation("org.apache.commons:commons-collections4:4.5.0")
    implementation("com.zaxxer:SparseBitSet:1.3")
    implementation("com.dineshdev:pdfbox-android:2.0.27.1")
    implementation("org.commonmark:commonmark:0.33.0")
    implementation("org.jsoup:jsoup:1.22.1")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
}
