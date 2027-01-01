package com.teledisco.explorer.index

import org.json.JSONArray
import org.json.JSONObject

class NewPart(val msgId: Long, val size: Long, val channelId: Long?)
class NewFile(val path: String, val size: Long, val parts: List<NewPart>)

/** Edita o JSON do índice preservando todos os campos desconhecidos (meta, etc.). */
object IndexEditor {

    class Result(val json: String, val newRev: Long, val moved: Map<String, String> = emptyMap())

    private val BAD = Regex("[<>:\"|?*\\\\/\\u0000-\\u001f]")

    /** Devolve a mensagem de erro, ou null se o nome é válido (também no Windows). */
    fun validateName(name: String): String? = when {
        name.isBlank() -> "Digite um nome."
        name == "." || name == ".." -> "Nome inválido."
        name.endsWith(".") || name.endsWith(" ") -> "O nome não pode terminar com ponto ou espaço."
        BAD.containsMatchIn(name) -> "O nome não pode ter  \\ / : * ? \" < > |"
        name.length > 200 -> "Nome muito longo."
        else -> null
    }

    private fun childPath(parent: String, name: String) = if (parent == "/") "/$name" else "$parent/$name"

    private fun touch(root: JSONObject): Long {
        val rev = root.optLong("rev") + 1
        root.put("rev", rev)
        root.put("savedAt", System.currentTimeMillis())
        return rev
    }

    private fun pathsOf(arr: JSONArray): MutableSet<String> {
        val s = HashSet<String>(arr.length() * 2)
        for (i in 0 until arr.length()) s += arr.getJSONObject(i).getString("path").lowercase()
        return s
    }

    /** Índice inicial de uma conta nova. */
    fun newIndex(): String {
        val now = System.currentTimeMillis()
        val root = JSONObject()
        root.put("app", "teledrive")
        root.put("version", 1)
        root.put("rev", 1)
        root.put("savedAt", now)
        root.put("nodes", JSONArray().put(JSONObject().put("path", "/").put("type", "dir").put("mtime", now).put("ctime", now)))
        root.put("meta", JSONObject().put("pastas", JSONObject()).put("pastasMigradas", true))
        return root.toString()
    }

    // ---------- renomear ----------
    private fun renameNodes(root: JSONObject, oldPath: String, newName: String): Map<String, String> {
        val arr = root.getJSONArray("nodes")
        val newPath = childPath(parentOf(oldPath), newName)
        if (newPath.lowercase() != oldPath.lowercase() && newPath.lowercase() in pathsOf(arr)) {
            throw IllegalStateException("Já existe um item chamado \"$newName\" nesta pasta.")
        }
        val now = System.currentTimeMillis()
        val moved = LinkedHashMap<String, String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val p = o.getString("path")
            if (p == oldPath || p.startsWith("$oldPath/")) {
                val np = newPath + p.substring(oldPath.length)
                o.put("path", np)
                if (p == oldPath) o.put("mtime", now)
                moved[p] = np
            }
        }
        if (moved.isEmpty()) throw IllegalStateException("Item não encontrado no índice.")
        return moved
    }

    fun rename(json: String, oldPath: String, newName: String): Result {
        val root = JSONObject(json)
        val moved = renameNodes(root, oldPath, newName)
        val rev = touch(root)
        return Result(root.toString(), rev, moved)
    }

    /** Renomeia uma pasta da raiz (o canal é renomeado à parte). */
    fun renameRoot(json: String, oldPath: String, newName: String): Result {
        val root = JSONObject(json)
        val moved = renameNodes(root, oldPath, newName)
        val pastas = root.optJSONObject("meta")?.optJSONObject("pastas")
        val oldKey = oldPath.lowercase()
        val entry = pastas?.optJSONObject(oldKey)
        if (pastas != null && entry != null) {
            pastas.remove(oldKey)
            entry.put("path", "/$newName")
            entry.put("title", newName)
            pastas.put("/${newName.lowercase()}", entry)
        }
        val rev = touch(root)
        return Result(root.toString(), rev, moved)
    }

    // ---------- apagar ----------
    private fun removeNodes(root: JSONObject, paths: List<String>): Int {
        val arr = root.getJSONArray("nodes")
        val out = JSONArray()
        var removed = 0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val p = o.getString("path")
            if (paths.any { p == it || p.startsWith("$it/") }) removed++ else out.put(o)
        }
        root.put("nodes", out)
        return removed
    }

    fun delete(json: String, paths: List<String>): Result {
        val root = JSONObject(json)
        if (removeNodes(root, paths) == 0) throw IllegalStateException("Nada para apagar no índice.")
        val rev = touch(root)
        return Result(root.toString(), rev)
    }

    /** Remove uma pasta da raiz do índice e a entrada dela em meta.pastas. */
    fun removeRoot(json: String, path: String): Result {
        val root = JSONObject(json)
        removeNodes(root, listOf(path))
        root.optJSONObject("meta")?.optJSONObject("pastas")?.remove(path.lowercase())
        val rev = touch(root)
        return Result(root.toString(), rev)
    }

    // ---------- criar ----------
    fun mkdir(json: String, parent: String, name: String): Result {
        val root = JSONObject(json)
        val arr = root.getJSONArray("nodes")
        val path = childPath(parent, name)
        if (path.lowercase() in pathsOf(arr)) throw IllegalStateException("Já existe um item chamado \"$name\" aqui.")
        val now = System.currentTimeMillis()
        arr.put(JSONObject().put("path", path).put("type", "dir").put("mtime", now).put("ctime", now))
        val rev = touch(root)
        return Result(root.toString(), rev)
    }

    /** Nova pasta da raiz, ligada a um canal recém-criado. */
    fun addRootFolder(json: String, name: String, channelId: Long): Result {
        val root = JSONObject(json)
        val arr = root.getJSONArray("nodes")
        val path = "/$name"
        if (path.lowercase() in pathsOf(arr)) throw IllegalStateException("Já existe uma pasta \"$name\" na raiz.")
        val now = System.currentTimeMillis()
        arr.put(JSONObject().put("path", path).put("type", "dir").put("mtime", now).put("ctime", now))
        val meta = root.optJSONObject("meta") ?: JSONObject().also { root.put("meta", it) }
        val pastas = meta.optJSONObject("pastas") ?: JSONObject().also { meta.put("pastas", it) }
        pastas.put(
            path.lowercase(),
            JSONObject().put("path", path).put("title", name)
                .put("ref", JSONObject().put("type", "channel").put("id", channelId.toString()))
                .put("lastId", 0).put("at", now),
        )
        val rev = touch(root)
        return Result(root.toString(), rev)
    }

    // ---------- adicionar / restaurar arquivos ----------
    private fun refOf(root: JSONObject, channelId: Long): JSONObject {
        val pastas = root.optJSONObject("meta")?.optJSONObject("pastas")
        if (pastas != null) {
            for (k in pastas.keys()) {
                val ref = pastas.optJSONObject(k)?.optJSONObject("ref")
                if (ref != null && ref.optString("id") == channelId.toString()) return JSONObject(ref.toString())
            }
        }
        return JSONObject().put("type", "channel").put("id", channelId.toString())
    }

    private fun uniquePath(path: String, used: Set<String>, isDir: Boolean = false): String {
        if (path.lowercase() !in used) return path
        val dir = parentOf(path)
        val name = path.substringAfterLast('/')
        val base = if (isDir) name else name.substringBeforeLast('.', name)
        val ext = if (!isDir && '.' in name) "." + name.substringAfterLast('.') else ""
        var i = 1
        while (true) {
            val cand = childPath(dir, "$base ($i)$ext")
            if (cand.lowercase() !in used) return cand
            i++
        }
    }

    private fun ensureDirs(arr: JSONArray, used: MutableSet<String>, path: String, now: Long) {
        var p = parentOf(path)
        val missing = ArrayList<String>()
        while (p != "/" && p.lowercase() !in used) { missing += p; p = parentOf(p) }
        for (m in missing.reversed()) {
            arr.put(JSONObject().put("path", m).put("type", "dir").put("mtime", now).put("ctime", now))
            used += m.lowercase()
        }
    }

    fun resolveUniqueDest(used: MutableSet<String>, destDir: String, name: String, isDir: Boolean): String {
        val raw = childPath(destDir, name)
        val resolved = uniquePath(raw, used, isDir = isDir)
        used += resolved.lowercase()
        return resolved
    }

    /** Move arquivos e pastas dentro do mesmo canal (só atualiza caminhos no índice). */
    fun moveSameChannel(json: String, srcPaths: List<String>, destDir: String): Result {
        val root = JSONObject(json)
        val arr = root.getJSONArray("nodes")
        val now = System.currentTimeMillis()
        val moved = LinkedHashMap<String, String>()

        val movingSet = HashSet<String>()
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i).getString("path")
            if (srcPaths.any { s -> p == s || p.startsWith("$s/") }) movingSet += p.lowercase()
        }
        val used = pathsOf(arr).apply { removeAll(movingSet) }
        val newDirs = LinkedHashSet<String>()

        for (src in srcPaths) {
            if (destDir == src || destDir.startsWith("$src/")) {
                throw IllegalStateException("Não é possível mover uma pasta para dentro dela mesma.")
            }
            var srcIsDir = false
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.getString("path") == src) {
                    srcIsDir = o.getString("type") == "dir"
                    break
                }
            }
            val destTop = resolveUniqueDest(used, destDir, src.substringAfterLast('/'), srcIsDir)
            if (destDir != "/" && destDir.lowercase() !in used) newDirs += destDir

            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val p = o.getString("path")
                if (p == src || p.startsWith("$src/")) {
                    val np = destTop + p.substring(src.length)
                    o.put("path", np)
                    used += np.lowercase()
                    if (p == src) o.put("mtime", now)
                    if (o.getString("type") != "dir") moved[p] = np
                }
            }
        }
        for (d in newDirs) ensureDirs(arr, used, "$d/_", now)
        val rev = touch(root)
        return Result(root.toString(), rev, moved)
    }

    /** Aplica cópia ou movimentação entre canais diferentes. */
    fun applyCopyOrCrossMove(
        json: String,
        newDirs: List<String>,
        newFiles: List<NewFile>,
        removePaths: List<String> = emptyList(),
        removeRoots: List<String> = emptyList(),
    ): Result {
        val root = JSONObject(json)
        if (removePaths.isNotEmpty()) removeNodes(root, removePaths)
        for (r in removeRoots) {
            removeNodes(root, listOf(r))
            root.optJSONObject("meta")?.optJSONObject("pastas")?.remove(r.lowercase())
        }
        val arr = root.getJSONArray("nodes")
        val used = pathsOf(arr)
        val now = System.currentTimeMillis()
        for (d in newDirs) {
            if (d != "/" && d.lowercase() !in used) {
                ensureDirs(arr, used, d, now)
                arr.put(JSONObject().put("path", d).put("type", "dir").put("mtime", now).put("ctime", now))
                used += d.lowercase()
            }
        }
        val addedMap = LinkedHashMap<String, String>()
        for (f in newFiles) {
            val path = uniquePath(f.path, used)
            ensureDirs(arr, used, path, now)
            used += path.lowercase()
            val parts = JSONArray()
            for (p in f.parts) {
                val o = JSONObject().put("msgId", p.msgId).put("size", p.size)
                if (p.channelId != null) o.put("chat", refOf(root, p.channelId)).put("dono", true)
                parts.put(o)
            }
            arr.put(
                JSONObject().put("path", path).put("type", "file").put("size", f.size)
                    .put("parts", parts).put("mtime", now).put("ctime", now),
            )
            addedMap[f.path] = path
        }
        val rev = touch(root)
        return Result(root.toString(), rev, addedMap)
    }

    /** Acrescenta arquivos já enviados ao Telegram (upload) ou tirados da lixeira (restaurar). */
    fun addFiles(json: String, files: List<NewFile>): Result = writeFiles(json, files, overwriteExisting = false)

    /** Grava arquivos no índice atualizando nós existentes no mesmo caminho (para novas versões de backup). */
    fun upsertFiles(json: String, files: List<NewFile>): Result = writeFiles(json, files, overwriteExisting = true)

    private fun writeFiles(json: String, files: List<NewFile>, overwriteExisting: Boolean): Result {
        val root = JSONObject(json)
        val arr = root.getJSONArray("nodes")
        val byPath = HashMap<String, JSONObject>(arr.length() * 2)
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            byPath[obj.getString("path").lowercase()] = obj
        }
        val used = byPath.keys.toMutableSet()
        val now = System.currentTimeMillis()
        val moved = LinkedHashMap<String, String>()
        for (f in files) {
            val existingObj = if (overwriteExisting) byPath[f.path.lowercase()] else null
            val parts = JSONArray()
            for (p in f.parts) {
                val o = JSONObject().put("msgId", p.msgId).put("size", p.size)
                if (p.channelId != null) o.put("chat", refOf(root, p.channelId)).put("dono", true)
                parts.put(o)
            }
            if (existingObj != null && existingObj.optString("type") == "file") {
                existingObj.put("size", f.size)
                existingObj.put("parts", parts)
                existingObj.put("mtime", now)
                moved[f.path] = existingObj.getString("path")
            } else {
                val path = uniquePath(f.path, used)
                ensureDirs(arr, used, path, now)
                used += path.lowercase()
                val obj = JSONObject().put("path", path).put("type", "file").put("size", f.size)
                    .put("parts", parts).put("mtime", now).put("ctime", now)
                arr.put(obj)
                byPath[path.lowercase()] = obj
                moved[f.path] = path
            }
        }
        val rev = touch(root)
        return Result(root.toString(), rev, moved)
    }

    /** Exporta apenas a estrutura de pastas virtuais (sem arquivos/mensagens). */
    fun exportFolderStructure(json: String): String {
        val root = JSONObject(json)
        val arr = root.getJSONArray("nodes")
        val dirs = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("type") == "dir") {
                dirs.put(
                    JSONObject()
                        .put("path", o.getString("path"))
                        .put("mtime", o.optLong("mtime"))
                        .put("ctime", o.optLong("ctime")),
                )
            }
        }
        return JSONObject()
            .put("app", "teledrive-folders")
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("dirs", dirs)
            .toString(2)
    }

    /** Importa pastas virtuais de uma estrutura exportada ou de outro catálogo do TeleDrive. */
    fun importFolderStructure(targetJson: String, structureJson: String): Result {
        val root = JSONObject(targetJson)
        val arr = root.getJSONArray("nodes")
        val used = pathsOf(arr)
        val src = JSONObject(structureJson)
        val now = System.currentTimeMillis()
        val importedPaths = ArrayList<String>()

        val dirsArr = src.optJSONArray("dirs")
        if (dirsArr != null) {
            for (i in 0 until dirsArr.length()) {
                val p = dirsArr.optJSONObject(i)?.optString("path").orEmpty()
                if (p.startsWith("/") && p != "/") importedPaths += p
            }
        } else {
            val nodesArr = src.optJSONArray("nodes")
            if (nodesArr != null) {
                for (i in 0 until nodesArr.length()) {
                    val o = nodesArr.optJSONObject(i) ?: continue
                    if (o.optString("type") == "dir") {
                        val p = o.optString("path")
                        if (p.startsWith("/") && p != "/") importedPaths += p
                    }
                }
            }
        }

        val added = LinkedHashMap<String, String>()
        for (raw in importedPaths.sortedBy { it.length }) {
            val clean = "/" + raw.trim('/').split('/').filter { it.isNotBlank() && it != "." && it != ".." }.joinToString("/")
            if (clean != "/" && clean.lowercase() !in used) {
                ensureDirs(arr, used, clean, now)
                arr.put(JSONObject().put("path", clean).put("type", "dir").put("mtime", now).put("ctime", now))
                used += clean.lowercase()
                added[clean] = clean
            }
        }
        val rev = touch(root)
        return Result(root.toString(), rev, added)
    }
}
