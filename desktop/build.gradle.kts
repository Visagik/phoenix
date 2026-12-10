import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.3"
}

group = "com.phoenix"
version = "3.9.68"

// Общая логика Phoenix (сбор, проверки, конфиги Xray) лежит в Android-модуле. Берём из него только «чистые» файлы без Android-классов:
// тот же список, который проверяет тестовый стенд tools/kt-harness. Копии лежат в build/ и в git не попадают.
val pureList = file("../tools/kt-harness/pure.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() }
val syncShared by tasks.registering(Sync::class) {
    // Theme.kt — палитра на чистом Compose Material 3, без Android-классов: окно использует те же цвета, что и телефон
    from("../app/src/main/java/com/phoenix/app") { include(pureList + "Theme.kt") }
    into(layout.buildDirectory.dir("shared/kotlin/com/phoenix/app"))
}
// Заглушки из стенда (те же файлы, что берёт tools/kt-harness): общие файлы зовут android.os.Build, BuildConfig.LITE и @RequiresApi.
// Stubs.kt не берём: в нём свой android.content.Context, а у десктопа он уже есть. Отдельная папка, чтобы Sync выше её не стирал.
val syncStubs by tasks.registering(Sync::class) {
    from("../tools/kt-harness") {
        include("StubsBuild.kt"); into("android/os")
    }
    from("../tools/kt-harness") {
        include("StubsBuildConfig.kt"); into("com/phoenix/app")
    }
    from("../tools/kt-harness") {
        include("StubsAnnotation.kt"); into("androidx/annotation")
    }
    into(layout.buildDirectory.dir("shared/stubs"))
}
// Версия для окна: из `version` выше в ресурс phoenix-desktop.properties (читает AppVersion.kt), чтобы не писать её в двух местах.
val genVersion by tasks.registering {
    val out = layout.buildDirectory.file("shared/appversion/phoenix-desktop.properties")
    val v = project.version.toString()
    inputs.property("version", v)
    outputs.file(out)
    doLast { out.get().asFile.apply { parentFile.mkdirs(); writeText("version=$v\n") } }
}
val syncAssets by tasks.registering(Sync::class) {
    from("../app/src/main/assets") { include("i18n/*.tsv", "geoip4.bin", "baseline_sources.tsv") }
    into(layout.buildDirectory.dir("shared/resources"))
}
kotlin.sourceSets.getByName("main").kotlin.srcDir(layout.buildDirectory.dir("shared/kotlin"))
kotlin.sourceSets.getByName("main").kotlin.srcDir(layout.buildDirectory.dir("shared/stubs"))
sourceSets["main"].resources.srcDir(layout.buildDirectory.dir("shared/resources"))
sourceSets["main"].resources.srcDir(layout.buildDirectory.dir("shared/appversion"))
tasks.named("compileKotlin") { dependsOn(syncShared, syncStubs) }
tasks.named("processResources") { dependsOn(syncAssets, genVersion) }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    // приём D-Bus от скрипта KWin (DbusActive.kt); для JDK 17, транспорт — встроенные unix-сокеты JDK
    implementation("com.github.hypfvieh:dbus-java-core:5.2.2")
    implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.2.2")
    // общий UpdateCheck разбирает ответ GitHub через org.json (на телефоне он есть в Android, на ПК — эта библиотека)
    implementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
}

tasks.test { useJUnit() }

compose.desktop {
    application {
        mainClass = "com.phoenix.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.AppImage)
            packageName = "phoenix"
            packageVersion = "3.9.68"
            description = "Phoenix: сбор и проверка VPN-конфигов"
            linux {
                menuGroup = "Network"
                appCategory = "Network"
            }
        }
    }
}
