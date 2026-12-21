// Движок терминала: эмуляция xterm на чистом Kotlin, без Android и без
// зависимостей. Тесты — обычный JUnit на станции.
plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation("junit:junit:4.13.2")
}
