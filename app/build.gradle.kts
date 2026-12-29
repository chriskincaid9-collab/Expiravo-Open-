plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
android {
    namespace = "org.expiravo.open"
    compileSdk = 35
    defaultConfig {
        applicationId = "org.expiravo.open"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.1.1"
    }
    val releaseKey = System.getenv("EXPIRAVO_KEYSTORE")
    if (!releaseKey.isNullOrBlank()) {
        signingConfigs {
            create("production") {
                storeFile = file(releaseKey)
                storePassword = requireNotNull(System.getenv("EXPIRAVO_KEY_PASSWORD"))
                keyAlias = "expiravo"
                keyPassword = requireNotNull(System.getenv("EXPIRAVO_KEY_PASSWORD"))
                storeType = "PKCS12"
            }
        }
        buildTypes {
            getByName("release") {
                signingConfig = signingConfigs.getByName("production")
            }
        }
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
}
