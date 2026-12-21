plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.0" apply false
    id("org.jetbrains.kotlin.jvm") version "2.1.0" apply false
}

// Сборка — вне дерева проекта: ~/.cache/builds на Linux,
// %LOCALAPPDATA%\builds на Windows.
val buildsRoot: File = System.getenv("LOCALAPPDATA")
    ?.let { File(it, "builds") }
    ?: File(System.getProperty("user.home"), ".cache/builds")
val projectBuilds = File(buildsRoot, "gradle/ddterm")

allprojects {
    val sub = if (path == ":") "root" else path.trimStart(':').replace(':', '/')
    layout.buildDirectory.set(File(projectBuilds, sub))
}
