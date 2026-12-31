// Single source of truth for the app version.
extra["appVersionCode"] = 1
extra["appVersionName"] = "0.1.0"

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
    id("org.jetbrains.kotlin.jvm") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    // Runs the Python bridge inside the app (MIT).
    id("com.chaquo.python") version "17.2.0" apply false
}
