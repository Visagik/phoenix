# Сжатие включено, переименование — нет: код открытый, а имена классов попадают в журнал и отчёты о сбоях.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*

# Ядро Xray вызывается по имени строкой (XrayCore.kt): классы нельзя переименовывать и удалять.
-keep class libv2ray.** { *; }
-keep class go.** { *; }
-dontwarn go.**
-dontwarn libv2ray.**

# Нативный туннель (hev-socks5-tunnel) ищет класс и методы по имени.
-keep class com.v2ray.ang.service.TProxyService { *; }
-keepclasseswithmembernames class * { native <methods>; }

# Обработчики ядра (app/src/xray): создаются по имени из XrayCore.
-keep class com.phoenix.app.xray.** { *; }

# Имя ищется строкой (XrayCore.registerProcessFinder): конструктор PhoenixProcessFinder принимает именно этот интерфейс.
-keep class kotlin.jvm.functions.Function5

# Работники WorkManager создаются по имени класса из базы задач. Правило есть и в самой библиотеке; здесь дублируется намеренно:
# своей фабрики работников в проекте нет, а потерянный конструктор ломает фоновые задачи только в release.
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Состояние экрана, сохранённое как Serializable (фильтр «Серверов»), читается обратно по полям.
-keepclassmembers class com.phoenix.app.** implements java.io.Serializable { <fields>; }
