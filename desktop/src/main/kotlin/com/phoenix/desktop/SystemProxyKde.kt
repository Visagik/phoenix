package com.phoenix.desktop

/**
 * Системный прокси KDE Plasma: настройки `kioslaverc` (группа «Proxy Settings») через `kwriteconfig6`/`kreadconfig6`,
 * затем сигнал KIO «перечитай настройки». Сигнал только ускоряет — если он не дошёл, программы возьмут настройки при запуске.
 */
class SystemProxyKde(private val run: (List<String>) -> CmdResult? = KwinScript::runCmd) : ProxyBackend {
    private fun ok(cmd: List<String>): Boolean = run(cmd)?.code == 0

    override fun available(): Boolean = run(ProxyPlan.kdeReadCmd("ProxyType"))?.code == 0

    override fun snapshot(): Map<String, String?>? {
        val reads = LinkedHashMap<String, String>()
        for (k in ProxyPlan.KDE_KEYS) {
            val r = run(ProxyPlan.kdeReadCmd(k))?.takeIf { it.code == 0 } ?: return null
            reads[k] = r.out
        }
        return ProxyPlan.kdeSnapshot(reads)
    }

    override fun enable(socksPort: Int, httpPort: Int): Boolean = apply(ProxyPlan.kdeEnable(socksPort, httpPort))

    override fun restore(before: Map<String, String?>?): Boolean = apply(ProxyPlan.kdeRestore(before))

    /** Все записи подряд (одна неудача не мешает остальным — при возврате важнее вернуть как можно больше), затем сигнал. */
    private fun apply(ops: List<KdeOp>): Boolean {
        var all = true
        for (op in ops) if (!ok(ProxyPlan.kdeWriteCmd(op))) all = false
        ok(ProxyPlan.KDE_NOTIFY_CMD)
        return all
    }
}
