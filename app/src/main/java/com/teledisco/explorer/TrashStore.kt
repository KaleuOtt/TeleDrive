package com.teledisco.explorer

import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.Part
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class TrashEntry(val id: Long, val label: String, val deletedAt: Long, val files: List<Node>)

/**
 * Lixeira local do app: os arquivos saem do índice, mas as mensagens continuam no Telegram
 * por 30 dias. Fica guardada só neste aparelho.
 */
object TrashStore {
    const val KEEP_MS = 30L * 24 * 3600 * 1000

    private fun file() = File(CatalogStorageMigrator.catalogDir(App.instance.filesDir), "trash.json")

    @Synchronized
    fun load(): List<TrashEntry> {
        val f = file()
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val fa = o.getJSONArray("files")
                val files = (0 until fa.length()).map { j ->
                    val n = fa.getJSONObject(j)
                    val pa = n.getJSONArray("parts")
                    Node(
                        n.getString("path"), false, n.optLong("size"), n.optLong("mtime"),
                        (0 until pa.length()).map { k ->
                            val p = pa.getJSONObject(k)
                            Part(p.getLong("msgId"), p.optLong("size"), if (p.has("channelId")) p.getLong("channelId") else null)
                        },
                    )
                }
                TrashEntry(o.getLong("id"), o.getString("label"), o.getLong("deletedAt"), files)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    private fun save(list: List<TrashEntry>) {
        val arr = JSONArray()
        for (e in list) {
            val fa = JSONArray()
            for (n in e.files) {
                val pa = JSONArray()
                for (p in n.parts) {
                    val po = JSONObject().put("msgId", p.msgId).put("size", p.size)
                    if (p.channelId != null) po.put("channelId", p.channelId)
                    pa.put(po)
                }
                fa.put(JSONObject().put("path", n.path).put("size", n.size).put("mtime", n.mtime).put("parts", pa))
            }
            arr.put(JSONObject().put("id", e.id).put("label", e.label).put("deletedAt", e.deletedAt).put("files", fa))
        }
        val f = file()
        val json = arr.toString()
        val tmp = File(f.parentFile ?: App.instance.filesDir, "${f.name}.tmp")
        tmp.writeText(json, Charsets.UTF_8)
        if (!tmp.renameTo(f)) {
            f.writeText(json, Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun add(label: String, files: List<Node>) {
        val list = load().toMutableList()
        list += TrashEntry(System.currentTimeMillis(), label, System.currentTimeMillis(), files)
        save(list)
    }

    fun remove(id: Long) = save(load().filter { it.id != id })
    fun removeMany(ids: Set<Long>) = save(load().filterNot { it.id in ids })
    fun expired(retentionDays: Int = 30): List<TrashEntry> {
        val keepMs = retentionDays.coerceIn(1, 365).toLong() * 24L * 3600L * 1000L
        return load().filter { System.currentTimeMillis() - it.deletedAt > keepMs }
    }
}
