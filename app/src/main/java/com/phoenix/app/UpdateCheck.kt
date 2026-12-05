package com.phoenix.app

/** Описание последнего релиза на GitHub (то, что нужно для плашки и уведомления). */
data class ReleaseInfo(val tag: String, val url: String, val apkUrl: String, val notes: String, val apkSha256: String = "", val apkSize: Long = 0L, val signingSha256: String = "", val signingSet: Set<String> = emptySet(), val variantsBoth: Boolean = false)

/**
 * Проверка новой версии приложения: чистая часть (разбор ответа GitHub и сравнение версий).
 * Сеть, уведомление и расписание — в [UpdateChecker].
 */
object UpdateCheck {
    const val API_URL = "https://api.github.com/repos/Visagik/phoenix/releases/latest"
    const val PAGE_URL = "https://github.com/Visagik/phoenix/releases/latest"

    private fun str(json: String, key: String): String? {
        val m = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json) ?: return null
        return unescape(m.groupValues[1])
    }

    private fun unescape(s: String): String {
        if (!s.contains('\\')) return s
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> {}
                    'u' -> if (i + 5 < s.length) { s.substring(i + 2, i + 6).toIntOrNull(16)?.let { sb.append(it.toChar()) }; i += 4 }
                    else -> sb.append(n)
                }
                i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    /**
     * Свой ли это файл: Lite-файл узнаётся по слову «lite» в ИМЕНИ файла (часть ссылки после последнего «/», без учёта регистра),
     * файл full — по его отсутствию. «Lite» в пути (имя репозитория, тег) не считается.
     */
    fun isOwnApk(url: String, lite: Boolean): Boolean = url.substringAfterLast('/').contains("lite", ignoreCase = true) == lite

    /** Имя файла отладочной сборки: слово «debug» в ИМЕНИ файла (часть ссылки после последнего «/»). Правило имён — в RELEASING.md. */
    fun isDebugApk(url: String): Boolean = url.substringAfterLast('/').contains("debug", ignoreCase = true)

    /** Канал обновлений: «debug» — для тестировщиков; всё остальное (в том числе «ещё не выбирал») — обычная версия. */
    const val CHANNEL_RELEASE = "release"
    const val CHANNEL_DEBUG = "debug"

    /**
     * Какой файл брать из релиза. Среди своих ([isOwnApk]) при [channel] = «debug» — файл с «debug» в имени, иначе файл без «debug».
     * Нужного нет (выпуск 3.9.69 и старые: один файл full) — первый свой, как раньше. У Lite один вариант, канал не учитывается.
     * Пусто, если своих файлов нет.
     */
    fun pickApk(urls: List<String>, lite: Boolean, channel: String?): String {
        val own = urls.filter { isOwnApk(it, lite) }
        if (lite) return own.firstOrNull().orEmpty()
        val wantDebug = channel == CHANNEL_DEBUG
        return own.firstOrNull { isDebugApk(it) == wantDebug } ?: own.firstOrNull().orEmpty()
    }

    /** В релизе есть оба файла full (и с «debug», и без): только тогда имеет смысл предлагать переход на тот же номер другим вариантом. */
    fun hasBothVariants(urls: List<String>, lite: Boolean): Boolean {
        if (lite) return false
        val own = urls.filter { isOwnApk(it, lite) }
        return own.any { isDebugApk(it) } && own.any { !isDebugApk(it) }
    }

    /**
     * Предложить ту же версию другим вариантом: канал выбран, в релизе есть оба файла, номер тот же, а установленный вариант
     * ([installedDebug]) не совпадает с выбранным. Номер не меньше и подпись та же, поэтому Android такую установку разрешает.
     * В Lite и без выбора — никогда.
     */
    fun sameVersionOffer(remoteTag: String, local: String, installedDebug: Boolean, channel: String?, variantsBoth: Boolean, lite: Boolean): Boolean {
        if (lite || !variantsBoth) return false
        if (channel != CHANNEL_RELEASE && channel != CHANNEL_DEBUG) return false
        if (numbers(remoteTag).isEmpty() || numbers(local).isEmpty()) return false
        if (isNewer(remoteTag, local) || isNewer(local, remoteTag)) return false
        return installedDebug != (channel == CHANNEL_DEBUG)
    }

    /** Ответ `releases/latest`; null — не похоже на релиз. Черновики и предрелизы API туда не отдаёт. */
    fun parse(json: String, lite: Boolean = LiteProfile.ON, channel: String? = null): ReleaseInfo? {
        val tag = str(json, "tag_name")?.trim().orEmpty()
        if (tag.isEmpty() || tag.length > 40) return null
        val url = str(json, "html_url")?.takeIf { it.startsWith("https://github.com/") } ?: PAGE_URL
        // в релизе может быть несколько APK (full и Lite): берём первый СВОЕГО варианта, а не просто первый
        val apkMatches = Regex("\"browser_download_url\"\\s*:\\s*\"(https://[^\"]+?\\.apk)\"").findAll(json).toList()
        val urls = apkMatches.map { it.groupValues[1] }
        val picked = pickApk(urls, lite, channel)
        val apkMatch = apkMatches.firstOrNull { it.groupValues[1] == picked && picked.isNotEmpty() }
        val apk = apkMatch?.groupValues?.get(1).orEmpty()
        // в описании файла контрольная сумма и размер идут ДО ссылки; берём то, что между предыдущей ссылкой (или началом) и этой
        var sha = ""
        var size = 0L
        if (apkMatch != null) {
            val before = json.substring(0, apkMatch.range.first)
            val own = before.substring(before.lastIndexOf("\"browser_download_url\"").coerceAtLeast(0))
            sha = Regex("\"digest\"\\s*:\\s*\"sha256:([0-9a-fA-F]{64})\"").findAll(own).lastOrNull()?.groupValues?.get(1)?.lowercase().orEmpty()
            size = Regex("\"size\"\\s*:\\s*(\\d{1,12})").findAll(own).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        }
        val body = str(json, "body") ?: ""
        return ReleaseInfo(tag, url, apk, body.take(600), sha, size, signingFromNotes(body), signingSetFromNotes(body), hasBothVariants(urls, lite))
    }

    /**
     * Отпечаток ключа подписи новой версии из описания релиза: строка «Подпись: <sha256>» (или «Signing: …»), хеш из 64 символов, можно с двоеточиями.
     * Пусто — в описании не указан (тогда о смене ключа станет известно только после скачивания).
     */
    fun signingFromNotes(body: String): String = signingSetFromNotes(body).firstOrNull().orEmpty()

    /**
     * Все отпечатки из строк «Подпись / Signing / Signature» в порядке появления (с двоеточиями и без, в любом регистре).
     * При ротации ключа в описании два отпечатка: первым — прежний (версии 3.9.65–3.9.68 берут первый найденный), вторым — новый.
     */
    fun signingSetFromNotes(body: String): Set<String> {
        val out = LinkedHashSet<String>()
        for (line in body.lines()) {
            val l = line.lowercase()
            if (!(l.contains("подпись") || l.contains("signing") || l.contains("signature"))) continue
            val hex = line.replace(Regex("(?<=[0-9a-fA-F]{2}):(?=[0-9a-fA-F]{2})"), "")
            Regex("(?<![0-9a-zA-Z])[0-9a-fA-F]{64}(?![0-9a-zA-Z])").findAll(hex).forEach { out += it.value.lowercase() }
        }
        return out
    }

    /** «v3.9.64» / «3.9.64-debug» → [3, 9, 64]; пустой список, если чисел нет. */
    fun numbers(version: String): List<Int> =
        Regex("\\d+").findAll(version.removePrefix("v").removePrefix("V").substringBefore('-')).mapNotNull { it.value.toIntOrNull() }.toList()

    /** true, если [remote] строго новее [local]. Нечитаемая версия считается не новее (лучше промолчать, чем звать к ложному обновлению). */
    fun isNewer(remote: String, local: String): Boolean {
        val r = numbers(remote)
        val l = numbers(local)
        if (r.isEmpty() || l.isEmpty()) return false
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Уведомлять о версии [tag], только если о ней ещё не сообщали ([notified] — последняя, о которой сообщили). */
    fun shouldNotify(tag: String, local: String, notified: String): Boolean = isNewer(tag, local) && tag != notified

    /** Файлы релизов этого репозитория лежат только по такому пути. */
    const val RELEASE_PATH = "/Visagik/phoenix/releases/download/"

    /**
     * Скачивать APK можно только из релизов этого репозитория на github.com и с двух узлов хранилища релизов
     * (на них GitHub перенаправляет; путь там не наш, поэтому проверяется только узел). Остальное — отказ.
     */
    fun trustedDownloadUrl(url: String): Boolean {
        val u = try { java.net.URI(url) } catch (_: Exception) { return false }
        if (u.scheme?.lowercase() != "https") return false
        if (u.rawUserInfo != null) return false
        val h = u.host?.lowercase() ?: return false
        if (h == "objects.githubusercontent.com" || h == "release-assets.githubusercontent.com") return true
        return h == "github.com" && (u.rawPath ?: "").startsWith(RELEASE_PATH)
    }

    /** Контрольная сумма обязательна: без неё ([expected] пустой) устанавливать нельзя — пользователю открывается страница релиза. */
    fun digestMatches(expected: String, actual: String): Boolean = expected.isNotEmpty() && expected.equals(actual, ignoreCase = true)

    /** Сколько места нужно: файл в кэше и его копия в сессии установки, плюс запас. Размер неизвестен — берём с запасом. */
    fun neededBytes(apkSize: Long): Long = (if (apkSize > 0) apkSize else 100_000_000L) * 2 + 20_000_000L
}

/**
 * Когда обновление придётся ставить с удалением приложения: подпись новой версии не совпадает с подписью установленной
 * (Android не ставит такое обновление поверх: данные приложения привязаны к ключу).
 */
object ReinstallPlan {
    /** По описанию релиза, до скачивания: известен отпечаток новой версии и он не совпал ни с одним из ключей установленной. */
    fun neededByRelease(ownCerts: Set<String>, releaseSigning: String): Boolean =
        neededByRelease(ownCerts, if (releaseSigning.isEmpty()) emptySet() else setOf(releaseSigning))

    /** Несколько отпечатков в описании (ротация): переустановка нужна, только если НИ ОДИН из них не совпал ни с одним ключом установленного приложения. */
    fun neededByRelease(ownCerts: Set<String>, releaseSigning: Set<String>): Boolean =
        releaseSigning.isNotEmpty() && ownCerts.isNotEmpty() &&
            releaseSigning.none { r -> ownCerts.any { it.equals(r, ignoreCase = true) } }

    /** По скачанному файлу (надёжнее описания): ключи файла и установленной версии не пересекаются. */
    fun neededByFile(ownCerts: Set<String>, fileCerts: Set<String>): Boolean =
        ownCerts.isNotEmpty() && fileCerts.isNotEmpty() && ownCerts.none { o -> fileCerts.any { it.equals(o, ignoreCase = true) } }

    /** Имя файла новой версии в Загрузках (виден после удаления приложения). */
    fun apkFileName(tag: String): String = "Phoenix-" + tag.filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }.replace(Regex("\\.{2,}"), ".").trim('.').ifEmpty { "new" } + ".apk"
}
