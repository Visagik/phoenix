package com.phoenix.desktop

/** Среда рабочего стола с точки зрения системного прокси. */
enum class ProxyEnv { KDE, GNOME, UNSUPPORTED }

/** Одна запись в `kioslaverc`: значение `null` — ключ удалить («ключа не было»). */
data class KdeOp(val key: String, val value: String?)

/**
 * Чистая часть системного прокси: какую среду нашли, что записать, что запомнить для отката и как сохранить запомненное
 * на диск (чтобы вернуть настройки, если Phoenix завершили аварийно). Процессов и файлов здесь нет.
 */
object ProxyPlan {
    // ---------- среда ----------

    private val GNOME_FAMILY = setOf("GNOME", "X-CINNAMON", "CINNAMON", "MATE", "UNITY", "BUDGIE", "PANTHEON", "DEEPIN")

    /** `XDG_CURRENT_DESKTOP` вида `KDE`, `KDE:Plasma`, `X-Cinnamon`, `GNOME:GNOME-Classic`, `ubuntu:GNOME`; KDE главнее остальных. */
    fun envOf(currentDesktop: String?): ProxyEnv {
        if (KwinScript.isKde(currentDesktop)) return ProxyEnv.KDE
        val tokens = currentDesktop.orEmpty().split(':').map { it.trim().uppercase() }
        return if (tokens.any { it in GNOME_FAMILY }) ProxyEnv.GNOME else ProxyEnv.UNSUPPORTED
    }

    /** Подпись для окна «Настройки». */
    fun describe(env: ProxyEnv, currentDesktop: String?): String = when (env) {
        ProxyEnv.KDE -> "KDE Plasma"
        ProxyEnv.GNOME -> "GNOME, Cinnamon, MATE"
        ProxyEnv.UNSUPPORTED -> "не поддерживается: " + currentDesktop.orEmpty().ifBlank { "XDG_CURRENT_DESKTOP не задан" }
    }

    /** Подсказка для программ, которые читают только переменные окружения (сеанс Phoenix не меняет: хватает новых процессов). */
    fun envHint(socksPort: Int, httpPort: Int): String =
        "export ALL_PROXY=socks5h://127.0.0.1:$socksPort http_proxy=http://127.0.0.1:$httpPort https_proxy=http://127.0.0.1:$httpPort no_proxy=localhost,127.0.0.1,::1"

    // ---------- GNOME, Cinnamon, MATE (gsettings) ----------

    const val GNOME_SCHEMA = "org.gnome.system.proxy"

    /** Что запоминаем: «схема ключ». Порядок значения не имеет, режим при возврате пишется последним. */
    val GNOME_KEYS: List<Pair<String, String>> = listOf(
        "$GNOME_SCHEMA.socks" to "host", "$GNOME_SCHEMA.socks" to "port",
        "$GNOME_SCHEMA.http" to "host", "$GNOME_SCHEMA.http" to "port",
        "$GNOME_SCHEMA.https" to "host", "$GNOME_SCHEMA.https" to "port",
        GNOME_SCHEMA to "mode",
    )

    /** Аргументы `gsettings` для включения. Режим `manual` — последним. */
    fun gnomeEnable(socksPort: Int, httpPort: Int): List<List<String>> = listOf(
        listOf("set", "$GNOME_SCHEMA.socks", "host", "'127.0.0.1'"),
        listOf("set", "$GNOME_SCHEMA.socks", "port", socksPort.toString()),
        listOf("set", "$GNOME_SCHEMA.http", "host", "'127.0.0.1'"),
        listOf("set", "$GNOME_SCHEMA.http", "port", httpPort.toString()),
        listOf("set", "$GNOME_SCHEMA.https", "host", "'127.0.0.1'"),
        listOf("set", "$GNOME_SCHEMA.https", "port", httpPort.toString()),
        listOf("set", GNOME_SCHEMA, "mode", "'manual'"),
    )

    /** Аргументы `gsettings` для возврата; без снимка просто выключаем. Режим — последним. */
    fun gnomeRestore(before: Map<String, String?>?): List<List<String>> {
        if (before == null) return listOf(listOf("set", GNOME_SCHEMA, "mode", "'none'"))
        return before.entries.filter { it.value != null }.sortedBy { it.key == "$GNOME_SCHEMA mode" }.map { (k, v) ->
            val (schema, key) = k.split(' ', limit = 2)
            listOf("set", schema, key, v!!)
        }
    }

    // ---------- KDE (kioslaverc) ----------

    const val KDE_FILE = "kioslaverc"
    const val KDE_GROUP = "Proxy Settings"

    /** Что запоминаем и возвращаем. `ProxyType` — последним при возврате и при включении. */
    val KDE_KEYS = listOf("httpProxy", "httpsProxy", "socksProxy", "NoProxyFor", "ReversedException", "ProxyType")

    /** Что `kreadconfig6 --default` печатает, если ключа в файле нет (иначе «нет ключа» не отличить от пустой строки). */
    const val ABSENT = "__phoenix_absent__"

    /** Адреса, которые идут мимо прокси: свой компьютер и частные сети (как в `ClientConfig`). */
    const val KDE_NO_PROXY = "localhost,127.0.0.1,::1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,169.254.0.0/16"

    /**
     * Формат значений — тот же, что пишет модуль «Прокси» в «Параметрах системы» KDE (`kproxydlg.cpp`): адрес со схемой,
     * затем **пробел** и порт: `http://127.0.0.1 8080`, `socks://127.0.0.1 1080`.
     */
    fun kdeAddress(scheme: String, port: Int) = "$scheme://127.0.0.1 $port"

    fun kdeEnable(socksPort: Int, httpPort: Int): List<KdeOp> = listOf(
        KdeOp("httpProxy", kdeAddress("http", httpPort)),
        KdeOp("httpsProxy", kdeAddress("http", httpPort)),
        KdeOp("socksProxy", kdeAddress("socks", socksPort)),
        KdeOp("NoProxyFor", KDE_NO_PROXY),
        KdeOp("ReversedException", "false"),
        KdeOp("ProxyType", "1"),
    )

    /** Снимок из ответов `kreadconfig6 --default ABSENT`: `ABSENT` значит «ключа не было». */
    fun kdeSnapshot(reads: Map<String, String>): Map<String, String?> =
        KDE_KEYS.associateWith { k -> reads[k]?.let { if (it == ABSENT) null else it } }

    /** Возврат: прежние значения (отсутствовавшие ключи удаляются), `ProxyType` последним; без снимка — прокси выключается. */
    fun kdeRestore(before: Map<String, String?>?): List<KdeOp> {
        if (before == null) return listOf(KdeOp("ProxyType", "0"))
        return KDE_KEYS.filter { before.containsKey(it) }.map { KdeOp(it, before[it]) }
    }

    fun kdeReadCmd(key: String) = listOf("kreadconfig6", "--file", KDE_FILE, "--group", KDE_GROUP, "--key", key, "--default", ABSENT)

    fun kdeWriteCmd(op: KdeOp): List<String> {
        val base = listOf("kwriteconfig6", "--file", KDE_FILE, "--group", KDE_GROUP, "--key", op.key)
        return if (op.value == null) base + "--delete" else base + op.value
    }

    /** Сигнал KIO «перечитай kioslaverc» (путь и интерфейс как у `KSaveIOConfig::updateRunningIOSlaves`; пустая строка — для всех). */
    val KDE_NOTIFY_CMD = listOf("dbus-send", "--session", "--type=signal", "/KIO/Scheduler", "org.kde.KIO.Scheduler.reparseSlaveConfiguration", "string:")

    // ---------- файл отката ----------

    private const val HEADER = "phoenix-proxy-before 1"

    /** Текст файла отката или null, если значение не помещается в строку (тогда на диск не пишем). */
    fun encodeBackup(env: ProxyEnv, before: Map<String, String?>): String? {
        val sb = StringBuilder(HEADER).append('\n').append("env=").append(env.name).append('\n')
        for ((k, v) in before) {
            if (k.contains('\t') || k.contains('\n') || (v != null && (v.contains('\n') || v.contains('\r')))) return null
            sb.append(k).append('\t').append(if (v == null) "-" else "=$v").append('\n')
        }
        return sb.toString()
    }

    /** Обратное к [encodeBackup]; испорченный файл — null. */
    fun decodeBackup(text: String): Pair<ProxyEnv, Map<String, String?>>? {
        val lines = text.split('\n').filter { it.isNotEmpty() }
        if (lines.size < 2 || lines[0] != HEADER || !lines[1].startsWith("env=")) return null
        val env = ProxyEnv.values().firstOrNull { it.name == lines[1].removePrefix("env=") } ?: return null
        val map = LinkedHashMap<String, String?>()
        for (l in lines.drop(2)) {
            val i = l.indexOf('\t')
            if (i <= 0) return null
            val tail = l.substring(i + 1)
            map[l.substring(0, i)] = when {
                tail == "-" -> null
                tail.startsWith("=") -> tail.substring(1)
                else -> return null
            }
        }
        return env to map
    }
}
