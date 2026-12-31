// WeLumen — WeChat UI Beautifier · LSPosed module
// Build: place in Android Studio project, or:
//   javac -classpath android.jar:libxposed-api.jar -d out $(find src -name '*.java')
//   d8 --release out/**/*.class --lib android.jar --output dex/
//   zip into apk with AndroidManifest + assets/xposed_init, sign, flash via LSPosed.
plugins {
    id("com.android.application")
}
android {
    namespace = "com.welumen.hook"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.welumen.hook"
        minSdk = 27          // Android 8.1+, RRO with idmap2 requires 8.1
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes.release.isMinifyEnabled = false
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
dependencies {
    compileOnly("de.robv.android.xposed:api:82")
    // or io.github.libxposed:api:100 for modern LSPosed
    compileOnly(files("libs/android.jar"))
}
