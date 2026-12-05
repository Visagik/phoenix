package com.phoenix.desktop

/** Что умеет любая реализация системного прокси. Снимок: ключ → значение, `null` — ключа не было. */
interface ProxyBackend {
    fun available(): Boolean
    fun snapshot(): Map<String, String?>?
    fun enable(socksPort: Int, httpPort: Int): Boolean
    fun restore(before: Map<String, String?>?): Boolean
}

/** Системный прокси через gsettings (GNOME, Cinnamon — Linux Mint, MATE). Поведение прежнее, только вынесено из `SystemProxy.kt`. */
class SystemProxyGnome(private val run: (List<String>) -> CmdResult? = KwinScript::runCmd) : ProxyBackend {
    private fun gs(vararg args: String): String? = run(listOf("gsettings") + args)?.takeIf { it.code == 0 }?.out

    override fun available(): Boolean = gs("get", ProxyPlan.GNOME_SCHEMA, "mode") != null

    override fun snapshot(): Map<String, String?>? {
        val m = LinkedHashMap<String, String?>()
        for ((schema, key) in ProxyPlan.GNOME_KEYS) m["$schema $key"] = gs("get", schema, key) ?: return null
        return m
    }

    override fun enable(socksPort: Int, httpPort: Int): Boolean = ProxyPlan.gnomeEnable(socksPort, httpPort).all { gs(*it.toTypedArray()) != null }

    override fun restore(before: Map<String, String?>?): Boolean {
        var ok = true
        for (cmd in ProxyPlan.gnomeRestore(before)) if (gs(*cmd.toTypedArray()) == null) ok = false
        return ok
    }
}
