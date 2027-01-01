package com.teledisco.explorer.index

import org.json.JSONObject

/** Lê o índice do TeleDrive (`teledrive-indice.json` ou formato legado `teledisco-indice.json`). */
object IndexParser {

    private val SUPPORTED_APP_IDS = setOf("teledrive", "xerife-teledisco")

    fun parse(json: String): TeleIndex {
        val root = JSONObject(json)
        require(root.optString("app") in SUPPORTED_APP_IDS) { "Este arquivo não é um índice do TeleDrive." }

        val arr = root.getJSONArray("nodes")
        val map = LinkedHashMap<String, Node>(arr.length() + 16)

        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val path = o.getString("path")
            val isDir = o.getString("type") == "dir"
            val parts = ArrayList<Part>()
            if (!isDir) {
                val pa = o.optJSONArray("parts")
                if (pa != null) {
                    for (j in 0 until pa.length()) {
                        val p = pa.getJSONObject(j)
                        val chat = p.optJSONObject("chat")
                        parts += Part(
                            msgId = p.getLong("msgId"),
                            size = p.optLong("size"),
                            channelId = chat?.optString("id")?.toLongOrNull(),
                        )
                    }
                }
            }
            map[path] = Node(
                path = path,
                isDir = isDir,
                size = o.optLong("size"),
                mtime = o.optLong("mtime"),
                parts = parts,
                ctime = o.optLong("ctime"),
            )
        }

        // Garante a raiz e as pastas-pai que por acaso não estejam no índice.
        if ("/" !in map) map["/"] = Node("/", true, 0, 0, emptyList())
        for (path in map.keys.toList()) {
            var p = parentOf(path)
            while (p != "/" && p !in map) {
                map[p] = Node(p, true, 0, 0, emptyList())
                p = parentOf(p)
            }
        }

        val children = HashMap<String, MutableList<Node>>()
        for (n in map.values) {
            if (n.path == "/") continue
            children.getOrPut(parentOf(n.path)) { ArrayList() }.add(n)
        }

        val channels = HashMap<String, Long>()
        val pastas = root.optJSONObject("meta")?.optJSONObject("pastas")
        if (pastas != null) {
            for (key in pastas.keys()) {
                val id = pastas.optJSONObject(key)?.optJSONObject("ref")?.optString("id")?.toLongOrNull()
                if (id != null) channels[key.lowercase()] = id
            }
        }

        return TeleIndex(root.optLong("rev"), map, children, channels)
    }
}
