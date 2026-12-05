package com.phoenix.app

import android.content.Context

/** Что делает пользователь сейчас: какое приложение (или сайт в браузере) открыто и к какой цели оно относится. */
object AppContext {
    class Now(
        val pkg: String?,
        val site: String?,
        /** Цель открытого приложения или сайта (если она есть среди целей) */
        val target: Target?,
        /** Цели других недавно открытых приложений */
        val others: List<Target>,
    ) {
        val label: String
            get() = when {
                site != null -> "сайт $site" + (target?.let { " («${it.label}»)" } ?: "")
                target != null -> target.label
                else -> pkg.orEmpty()
            }
        val checkUrl: String? get() = target?.checkUrl ?: site?.let { "https://$it/" }

        /**
         * То же для журнала: описание службы обещает «домен хранится только в памяти», а журнал лежит на диске, входит в
         * резервную копию и в отчёт, который отправляют другим людям (находка Фейбла №7). Домен показываем целиком только
         * для Gemini/NotebookLM (ради них и работает DIAG), для остальных — первая буква и зона: «сайт m***.ru».
         */
        val logLabel: String
            get() = when {
                site != null -> "сайт " + (if (GoogleDiag.relevant(pkg, site)) site else LogMask.host(site)) + (target?.let { " («${it.label}»)" } ?: "")
                else -> label
            }
    }

    /** Пакет с признаком системного (предустановленный, в том числе обновлённый из магазина — «Безопасность» и «Заметки» MIUI обновляются). Узнать не удалось — считаем обычным. */
    private fun isSystemApp(context: Context, pkg: String): Boolean = try {
        (context.packageManager.getApplicationInfo(pkg, 0).flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
    } catch (_: Throwable) {
        false
    }

    fun now(context: Context, targets: List<Target>): Now? {
        val recent = if (ForegroundWatcher.hasAccess(context)) try { ForegroundWatcher.recent(context) } catch (_: Throwable) { emptyList() } else emptyList()
        // системные пакеты (не цели, не браузеры и не известные приложения) приложением пользователя не считаются: берём следующий из недавних
        val counted = recent.filter { p ->
            UserApp.counts(p, isSystemApp(context, p), targets.any { it.kind == TargetKind.APP && it.value == p }, BrowserBars.isBrowser(p), KnownApps.checkUrlFor(p) != null)
        }
        val seen = CurrentSite.fresh(System.currentTimeMillis())
        val pkg = counted.firstOrNull() ?: seen?.pkg
        if (pkg == null) return null
        val site = if (BrowserBars.isBrowser(pkg) && seen != null && seen.pkg == pkg) seen.host else null
        val target = if (site != null) SiteMatch.targetFor(site, targets) else targets.firstOrNull { it.kind == TargetKind.APP && it.value == pkg }
        val others = counted.drop(1).mapNotNull { p -> targets.firstOrNull { it.kind == TargetKind.APP && it.value == p } }.filter { it.id != target?.id }
        return Now(pkg, site, target, others)
    }
}
