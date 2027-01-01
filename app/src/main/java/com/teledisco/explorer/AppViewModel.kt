package com.teledisco.explorer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.teledisco.explorer.backup.BackupFileVersion
import com.teledisco.explorer.index.Album
import com.teledisco.explorer.index.IndexEditor
import com.teledisco.explorer.index.IndexParser
import com.teledisco.explorer.index.NewFile
import com.teledisco.explorer.index.NewPart
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.TeleIndex
import com.teledisco.explorer.index.ext
import com.teledisco.explorer.index.isAudio
import com.teledisco.explorer.index.isDocument
import com.teledisco.explorer.index.isImage
import com.teledisco.explorer.index.isMedia
import com.teledisco.explorer.index.isPlayableMedia
import com.teledisco.explorer.index.isVideo
import com.teledisco.explorer.index.parentOf
import com.teledisco.explorer.tg.ChannelMissingException
import com.teledisco.explorer.tg.TdClient
import com.teledisco.explorer.tg.TdException
import com.teledisco.explorer.ui.fmtDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import org.json.JSONObject
import java.io.File

enum class SortMode { NAME, SIZE, DATE, TYPE }
enum class Tab { FILES, GALLERY, DOWNLOADS, DASHBOARD, SETTINGS }

class AppViewModel : ViewModel() {

    private val app = App.instance
    private val tg = app.tg
    val downloads = app.downloads
    val backup = app.backup
    val backupSettings = backup.settings
    val backupProgress = backup.progress
    val backupRuns = backup.runs
    val backupFolderStatuses = backup.folderStatuses
    val backupCount = backup.confirmedCount
    val localStorageSettings = LocalStorageConfig.settings
    val localStorageStatus = MutableStateFlow(LocalStorageConfig.inspectStatus(app))
    val storagePermissions = MutableStateFlow(StoragePermissions.inspect(app))
    val userPrefs = AppPrefsStore.state
    val transferStats = downloads.stats
    val auth = tg.auth
    val connectionState = tg.connectionState
    private val main = Handler(Looper.getMainLooper())

    sealed interface IndexState {
        data object Idle : IndexState
        data object Loading : IndexState
        data object NoChannel : IndexState
        data class Error(val message: String) : IndexState
        data class Loaded(val index: TeleIndex) : IndexState
    }

    val tab = MutableStateFlow(userPrefs.value.startTab.tab)
    val themeMode: StateFlow<Int> = userPrefs.map { it.themeMode }
        .stateIn(viewModelScope, SharingStarted.Eagerly, userPrefs.value.themeMode)
    val indexState = MutableStateFlow<IndexState>(IndexState.Idle)
    val path = MutableStateFlow("/")
    val recentMode = MutableStateFlow(userPrefs.value.startTab.openRecent)
    val favoritesMode = MutableStateFlow(false)
    val query = MutableStateFlow("")
    val contentSearch = MutableStateFlow(false)
    val typeFilter = MutableStateFlow(FileTypeFilter.ALL)
    val extFilter = MutableStateFlow<String?>(null)
    val grid = MutableStateFlow(userPrefs.value.defaultGrid)
    val sort = MutableStateFlow(userPrefs.value.defaultSort)
    val selection = MutableStateFlow<Set<String>>(emptySet())
    val galleryOpen = MutableStateFlow<String?>(null)
    val opBusy = MutableStateFlow<String?>(null)
    val localCacheBytes = MutableStateFlow(tg.localCacheBytes())
    val appLocked = MutableStateFlow(userPrefs.value.hasAppLock)
    private var lockBackgroundAtMs = 0L

    /** Arquivos recebidos pelo "Compartilhar" do Android, esperando uma pasta para o envio. */
    val incoming = App.instance.incoming

    data class ViewerState(val items: List<Node>, val index: Int, val startSlideshow: Boolean = false)
    val viewer = MutableStateFlow<ViewerState?>(null)
    val universalViewer = MutableStateFlow<com.teledisco.explorer.viewer.UniversalViewerTarget?>(null)

    data class ClipboardState(val nodes: List<Node>, val isMove: Boolean)
    val clipboard = MutableStateFlow<ClipboardState?>(null)

    data class ThumbSyncProgress(
        val active: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val ok: Int = 0,
        val failed: Int = 0,
    )
    val thumbProgress = MutableStateFlow(ThumbSyncProgress())
    private var thumbJob: Job? = null

    /** null = tela principal de Config.; "trash" = lixeira. */
    val settingsPage = MutableStateFlow<String?>(null)
    val trash = MutableStateFlow(TrashStore.load())
    private var purged = false

    val authBusy = MutableStateFlow(false)
    val authError = MutableStateFlow<String?>(null)
    val offlineMode = MutableStateFlow(tg.isTdlibOffline())

    private var loadJob: Job? = null
    private var remoteRefreshJob: Job? = null
    @Volatile
    private var lastIndexSyncAtMs = 0L
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    data class IndexStats(
        val fileCount: Int = 0,
        val dirCount: Int = 0,
        val channelCount: Int = 0,
        val photoCount: Int = 0,
        val videoCount: Int = 0,
        val audioCount: Int = 0,
        val docCount: Int = 0,
        val otherCount: Int = 0,
        val photoBytes: Long = 0L,
        val videoBytes: Long = 0L,
        val audioBytes: Long = 0L,
        val docBytes: Long = 0L,
        val otherBytes: Long = 0L,
        val usedBytes: Long = 0L,
    )

    val usedBytes: StateFlow<Long> = indexState.map { st ->
        val idx = (st as? IndexState.Loaded)?.index ?: return@map 0L
        idx.nodes.values.asSequence().filter { !it.isDir }.sumOf { it.size }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    val indexStats: StateFlow<IndexStats> = indexState.map { st ->
        val idx = (st as? IndexState.Loaded)?.index ?: return@map IndexStats()
        var files = 0
        var dirs = 0
        var photos = 0
        var videos = 0
        var audios = 0
        var docs = 0
        var others = 0
        var photoBytes = 0L
        var videoBytes = 0L
        var audioBytes = 0L
        var docBytes = 0L
        var otherBytes = 0L
        var bytes = 0L
        for (n in idx.nodes.values) {
            if (n.path == "/") continue
            if (n.isDir) {
                dirs++
            } else {
                files++
                bytes += n.size
                when {
                    n.isImage() -> { photos++; photoBytes += n.size }
                    n.isVideo() -> { videos++; videoBytes += n.size }
                    n.isAudio() -> { audios++; audioBytes += n.size }
                    n.isDocument() -> { docs++; docBytes += n.size }
                    else -> { others++; otherBytes += n.size }
                }
            }
        }
        IndexStats(
            fileCount = files,
            dirCount = dirs,
            channelCount = idx.channels.size + 1,
            photoCount = photos,
            videoCount = videos,
            audioCount = audios,
            docCount = docs,
            otherCount = others,
            photoBytes = photoBytes,
            videoBytes = videoBytes,
            audioBytes = audioBytes,
            docBytes = docBytes,
            otherBytes = otherBytes,
            usedBytes = bytes,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, IndexStats())

    /** Tamanho acumulado recursivamente para cada pasta virtual. */
    val folderSizes: StateFlow<Map<String, Long>> = indexState.map { st ->
        val idx = (st as? IndexState.Loaded)?.index ?: return@map emptyMap()
        val totals = HashMap<String, Long>(256)
        for (n in idx.nodes.values) {
            if (n.isDir || n.size <= 0L) continue
            var p = parentOf(n.path)
            while (true) {
                totals[p] = (totals[p] ?: 0L) + n.size
                if (p == "/") break
                p = parentOf(p)
            }
        }
        totals
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val availableExtensions: StateFlow<List<String>> = indexState.map { st ->
        val idx = (st as? IndexState.Loaded)?.index ?: return@map emptyList()
        idx.nodes.values.asSequence()
            .filter { !it.isDir }
            .map { it.ext() }
            .filter { it.isNotEmpty() && it.length <= 8 }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(18)
            .map { it.key }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private fun matchesTypeFilter(n: Node, tf: FileTypeFilter): Boolean = when (tf) {
        FileTypeFilter.ALL -> true
        FileTypeFilter.IMAGES -> n.isImage()
        FileTypeFilter.VIDEOS -> n.isVideo()
        FileTypeFilter.AUDIO -> n.isAudio()
        FileTypeFilter.DOCS -> n.isDocument()
        FileTypeFilter.FOLDERS -> n.isDir
    }

    private fun isVisibleUnderHidden(n: Node, hidden: Set<String>, showHidden: Boolean): Boolean {
        if (showHidden || hidden.isEmpty()) return true
        return hidden.none { h -> n.path == h || n.path.startsWith("$h/") }
    }

    private fun buildTdDocsIndex(): Map<String, File> {
        val cacheDir = File(app.getExternalFilesDir(null) ?: app.filesDir, "td-files/documents")
        val files = cacheDir.takeIf { it.exists() }?.listFiles() ?: return emptyMap()
        val map = HashMap<String, File>(files.size)
        for (f in files) {
            if (f.isFile) map["${f.name.lowercase()}|${f.length()}"] = f
        }
        return map
    }

    private fun streamContainsTerm(f: File, term: String): Boolean = runCatching {
        f.bufferedReader(Charsets.UTF_8).use { reader ->
            var line = reader.readLine()
            var readChars = 0
            while (line != null && readChars < 2 * 1024 * 1024) {
                if (line.contains(term, ignoreCase = true)) return@runCatching true
                readChars += line.length + 1
                line = reader.readLine()
            }
            false
        }
    }.getOrDefault(false)

    private fun matchesContentIfCached(n: Node, term: String, tdDocsByKey: Map<String, File>): Boolean {
        if (n.isDir || !n.isDocument() || n.size > 2L * 1024 * 1024) return false
        val f = com.teledisco.explorer.viewer.ViewerCacheManager.findCachedFileSync(app, n)
            ?: tdDocsByKey["${n.name.lowercase()}|${n.size}"]
            ?: return false
        return streamContainsTerm(f, term)
    }

    val items: StateFlow<List<Node>> = combine(
        indexState,
        path,
        recentMode,
        favoritesMode,
        query,
        sort,
        typeFilter,
        extFilter,
        contentSearch,
        userPrefs,
    ) { arr ->
        val st = arr[0] as IndexState
        val p = arr[1] as String
        val rec = arr[2] as Boolean
        val favOnly = arr[3] as Boolean
        val q = arr[4] as String
        val s = arr[5] as SortMode
        val tf = arr[6] as FileTypeFilter
        val ef = arr[7] as String?
        val searchContent = arr[8] as Boolean
        val prefs = arr[9] as UserPrefsState

        val idx = (st as? IndexState.Loaded)?.index ?: return@combine emptyList()
        val term = q.trim()
        val tdDocsByKey = if (term.length >= 2 && searchContent) buildTdDocsIndex() else emptyMap()
        val base = when {
            term.length >= 2 -> idx.nodes.values.asSequence()
                .filter { n ->
                    n.path != "/" &&
                        (n.name.contains(term, ignoreCase = true) ||
                            n.path.contains(term, ignoreCase = true) ||
                            (searchContent && matchesContentIfCached(n, term, tdDocsByKey)))
                }
                .take(300)
                .toList()
            favOnly -> prefs.favoritePaths.mapNotNull { idx.nodes[it] }
            rec -> idx.nodes.values.asSequence()
                .filter { !it.isDir }
                .sortedByDescending { it.mtime }
                .take(150)
                .toList()
            tf != FileTypeFilter.ALL || ef != null -> idx.nodes.values.asSequence()
                .filter { n -> n.path != "/" && (p == "/" || n.path.startsWith("$p/")) }
                .toList()
            else -> idx.children[p].orEmpty()
        }
        base.asSequence()
            .filter { isVisibleUnderHidden(it, prefs.hiddenPaths, prefs.showHiddenFiles) }
            .filter { matchesTypeFilter(it, tf) }
            .filter { n -> ef == null || (!n.isDir && n.ext() == ef) }
            .toList()
            .let { if (rec && term.length < 2 && s == SortMode.DATE) it else it.sortedWith(comparatorFor(s)) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val albums: StateFlow<List<Album>> = combine(indexState, userPrefs) { st, prefs ->
        val idx = (st as? IndexState.Loaded)?.index ?: return@combine emptyList()
        buildAlbums(idx, prefs.hiddenPaths, prefs.showHiddenFiles, prefs.favoriteAlbums)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        registerNetworkMonitor()
        viewModelScope.launch { downloads.indexChanged.collect { loadIndex(silent = true) } }
        viewModelScope.launch {
            tg.remoteIndexUpdates.collect {
                remoteRefreshJob?.cancel()
                remoteRefreshJob = viewModelScope.launch {
                    delay(1_200L)
                    if (!tg.indexMutex.isLocked && opBusy.value == null && auth.value is TdClient.Auth.Ready) {
                        loadIndex(silent = true)
                    }
                }
            }
        }
        viewModelScope.launch {
            tg.connectionState.collect { st ->
                when (st) {
                    is TdApi.ConnectionStateWaitingForNetwork -> offlineMode.value = true
                    is TdApi.ConnectionStateReady -> {
                        if (tg.isDeviceOnline()) {
                            val wasOffline = offlineMode.value
                            offlineMode.value = false
                            ThumbLoader.clearFailed()
                            if (auth.value is TdClient.Auth.Ready &&
                                (wasOffline || indexState.value is IndexState.Error) &&
                                !tg.indexMutex.isLocked
                            ) {
                                loadIndex(silent = true)
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
        viewModelScope.launch {
            auth.collect {
                if (it is TdClient.Auth.Ready && indexState.value is IndexState.Idle) {
                    loadIndex()
                    downloads.recoverPendingWhenReady()
                    if (tg.isDeviceOnline() &&
                        (backup.shouldAutoRecoverOnStart() || (backupSettings.value.enabled && backupSettings.value.sourceFolders.isNotEmpty()))
                    ) {
                        backup.triggerAsync(manual = false)
                    }
                }
            }
        }
    }

    private fun registerNetworkMonitor() {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                viewModelScope.launch {
                    val online = tg.isDeviceOnline()
                    offlineMode.value = !online
                    if (online) {
                        ThumbLoader.clearFailed()
                        if (auth.value is TdClient.Auth.Ready && !tg.indexMutex.isLocked && opBusy.value == null) {
                            loadIndex(silent = true)
                        }
                    }
                }
            }

            override fun onLost(network: Network) {
                viewModelScope.launch {
                    if (!tg.isDeviceOnline()) offlineMode.value = true
                }
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }
    }

    override fun onCleared() {
        networkCallback?.let { cb ->
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(cb) }
        }
        super.onCleared()
    }

    private fun comparatorFor(s: SortMode): Comparator<Node> {
        val byName = compareBy<Node, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val main: Comparator<Node> = when (s) {
            SortMode.NAME -> byName
            SortMode.SIZE -> compareByDescending<Node> { it.size }.then(byName)
            SortMode.DATE -> compareByDescending<Node> { it.mtime }.then(byName)
            SortMode.TYPE -> compareBy<Node, String>(String.CASE_INSENSITIVE_ORDER) { it.ext() }.then(byName)
        }
        return compareBy<Node> { !it.isDir }.then(main)
    }

    private fun buildAlbums(
        idx: TeleIndex,
        hiddenPaths: Set<String> = emptySet(),
        showHidden: Boolean = false,
        favAlbums: Set<String> = emptySet(),
    ): List<Album> {
        val media = idx.nodes.values.filter {
            it.isPlayableMedia() && isVisibleUnderHidden(it, hiddenPaths, showHidden)
        }
        val photos = media.filter { it.isImage() }.sortedByDescending { it.mtime }
        val videos = media.filter { it.isVideo() }.sortedByDescending { it.mtime }
        val audios = media.filter { it.isAudio() }.sortedByDescending { it.mtime }
        val folders = media.groupBy { parentOf(it.path) }
            .map { (p, l) ->
                Album(p, if (p == "/") "TeleDrive" else p.substringAfterLast('/'), l.sortedByDescending { it.mtime })
            }
            .sortedWith(compareByDescending<Album> { it.key in favAlbums }.thenBy { it.title.lowercase() })
        return buildList {
            if (photos.isNotEmpty()) add(Album("*photos", "Todas as fotos", photos))
            if (videos.isNotEmpty()) add(Album("*videos", "Todos os vídeos", videos))
            if (audios.isNotEmpty()) add(Album("*audios", "Todos os áudios", audios))
            addAll(folders)
        }.sortedWith(compareByDescending { it.key in favAlbums && !it.key.startsWith("*") })
    }

    fun toast(msg: String) {
        main.post { Toast.makeText(app, msg, Toast.LENGTH_LONG).show() }
    }

    fun setTheme(m: Int) {
        AppPrefsStore.update { it.copy(themeMode = m) }
    }

    // ---------- Login ----------
    private fun authCall(block: suspend () -> Unit) {
        authError.value = null
        authBusy.value = true
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                authError.value = e.message ?: "Erro desconhecido"
            } finally {
                authBusy.value = false
            }
        }
    }

    fun submitPhone(p: String) = authCall { tg.sendPhone(p.trim()) }
    fun submitCode(c: String) = authCall { tg.sendCode(c.trim()) }
    fun submitPassword(p: String) = authCall { tg.sendPassword(p) }
    fun logout() { viewModelScope.launch { runCatching { tg.logout() } } }

    // ---------- Índice ----------
    private suspend fun parseState(json: String): IndexState.Loaded {
        val idx = withContext(Dispatchers.Default) { IndexParser.parse(json) }
        if (path.value !in idx.nodes) path.value = "/"
        if (!purged) { purged = true; purgeExpiredTrash() }
        return IndexState.Loaded(idx)
    }

    fun loadIndex(silent: Boolean = false) {
        if (loadJob?.isActive == true) return
        if (!silent && tg.loadCachedIndexJson() == null) indexState.value = IndexState.Loading
        loadJob = viewModelScope.launch {
            try {
                val res = tg.fetchIndexForBrowsing()
                indexState.value = parseState(res.json)
                offlineMode.value = res.fromCache || tg.isTdlibOffline()
                if (!res.fromCache) {
                    lastIndexSyncAtMs = System.currentTimeMillis()
                    downloads.syncRecorded()
                    ThumbLoader.clearFailed()
                }
                localCacheBytes.value = tg.localCacheBytes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ChannelMissingException) {
                indexState.value = IndexState.NoChannel
            } catch (e: Exception) {
                val msg = e.message ?: "Falha ao carregar o índice"
                if (silent || indexState.value is IndexState.Loaded) {
                    if (!tg.isDeviceOnline()) offlineMode.value = true else toast(msg)
                } else {
                    indexState.value = IndexState.Error(msg)
                }
            }
        }
    }

    private val loaded: TeleIndex? get() = (indexState.value as? IndexState.Loaded)?.index

    // ---------- Navegação ----------
    fun openFolder(n: Node) {
        if (n.isDir) {
            favoritesMode.value = false
            typeFilter.value = FileTypeFilter.ALL
            extFilter.value = null
            goTo(n.path)
        }
    }

    fun goTo(p: String) {
        recentMode.value = false
        favoritesMode.value = false
        query.value = ""
        selection.value = emptySet()
        path.value = p
    }

    fun openRecent() {
        query.value = ""
        selection.value = emptySet()
        favoritesMode.value = false
        recentMode.value = true
        tab.value = Tab.FILES
    }

    fun openFavorites() {
        query.value = ""
        selection.value = emptySet()
        recentMode.value = false
        favoritesMode.value = true
        tab.value = Tab.FILES
    }

    fun up() { if (path.value != "/") goTo(parentOf(path.value)) }

    // ---------- Seleção ----------
    fun toggleSelect(n: Node) {
        selection.value = selection.value.let { if (n.path in it) it - n.path else it + n.path }
    }

    fun clearSelection() { selection.value = emptySet() }
    fun selectAll() { selection.value = items.value.map { it.path }.toSet() }
    fun selectPaths(paths: Collection<String>) { selection.value = paths.toSet() }
    fun selectedNodes(): List<Node> = selection.value.mapNotNull { loaded?.nodes?.get(it) }

    fun openTab(t: Tab) {
        clearSelection()
        if (t == Tab.FILES) {
            recentMode.value = false
            favoritesMode.value = false
        }
        if (t != Tab.SETTINGS) settingsPage.value = null
        tab.value = t
    }

    // ---------- Downloads / compartilhar ----------
    fun downloadNodes(nodes: List<Node>) {
        val idx = loaded ?: return
        startDownload(nodes, idx, false)
    }

    fun share(n: Node) {
        val idx = loaded ?: return
        if (n.isDir) {
            shareFolderCollection(n)
            return
        }
        val done = downloads.items.value.lastOrNull { it.node.path == n.path && it.status == DlStatus.DONE && it.uri != null }
        if (done != null) { downloads.shareEvents.tryEmit(done); return }
        startDownload(listOf(n), idx, true)
    }

    val shareMultiEvents = kotlinx.coroutines.flow.MutableSharedFlow<Pair<List<Uri>, String>>(extraBufferCapacity = 4)
    private var shareJob: Job? = null

    fun cancelShareJob() {
        shareJob?.cancel()
        shareJob = null
        opBusy.value = null
    }

    fun shareMultiple(nodes: List<Node>) {
        val idx = loaded ?: return
        val files = filesUnder(nodes, idx).distinctBy { it.path }
        if (files.isEmpty()) {
            toast("Nenhum arquivo encontrado para compartilhar.")
            return
        }
        if (files.size == 1) {
            share(files[0])
            return
        }
        if (opBusy.value != null) {
            toast("Aguarde a operação em andamento.")
            return
        }
        shareJob = app.appScope.launch {
            val uris = ArrayList<Uri>(files.size)
            val errors = ArrayList<String>()
            try {
                val shareDir = File(app.cacheDir, "share_multi").apply {
                    deleteRecursively()
                    mkdirs()
                }
                for ((i, f) in files.withIndex()) {
                    opBusy.value = "Preparando compartilhamento (${i + 1}/${files.size}): ${f.name}"
                    val res = runCatching {
                        val existingDl = downloads.items.value.lastOrNull {
                            it.node.path == f.path && it.status == DlStatus.DONE && it.uri != null
                        }?.uri
                        if (existingDl != null) {
                            Uri.parse(existingDl)
                        } else {
                            val local = com.teledisco.explorer.viewer.ViewerCacheManager.ensureLocalFile(app, f) { _, _, _ -> }
                            val dst = File(shareDir, "${i + 1}_${f.name}")
                            withContext(Dispatchers.IO) { local.copyTo(dst, overwrite = true) }
                            FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", dst)
                        }
                    }
                    res.fold(
                        onSuccess = { uris += it },
                        onFailure = { errors += "${f.name}: ${it.message ?: "falha"}" },
                    )
                }
                if (uris.isNotEmpty()) {
                    val label = "Compartilhar ${uris.size} arquivo(s)"
                    shareMultiEvents.tryEmit(uris to label)
                    if (errors.isNotEmpty()) {
                        toast("${uris.size} compartilhado(s); ${errors.size} falha(s): ${errors.first()}")
                    }
                } else {
                    toast("Não foi possível compartilhar: ${errors.firstOrNull() ?: "erro desconhecido"}")
                }
            } finally {
                opBusy.value = null
            }
        }
    }

    fun shareFolderCollection(folder: Node) {
        val idx = loaded ?: return
        val files = filesUnder(listOf(folder), idx)
        if (files.isEmpty()) {
            toast("A pasta \"${folder.name}\" está vazia.")
            return
        }
        toast("Preparando ${files.size} arquivo(s) da pasta \"${folder.name}\"…")
        shareMultiple(listOf(folder))
    }

    fun shareFolderAsZip(folder: Node) {
        val idx = loaded ?: return
        val files = filesUnder(listOf(folder), idx)
        if (files.isEmpty()) {
            toast("A pasta \"${folder.name}\" está vazia.")
            return
        }
        if (opBusy.value != null) {
            toast("Aguarde a operação em andamento.")
            return
        }
        shareJob = app.appScope.launch {
            try {
                val basePrefix = folder.path.trimEnd('/') + "/"
                val zipEntries = ArrayList<SharePackager.ZipSourceEntry>(files.size)
                val skipped = ArrayList<String>()
                for ((i, f) in files.withIndex()) {
                    opBusy.value = "Baixando para ZIP (${i + 1}/${files.size}): ${f.name}"
                    val res = runCatching {
                        com.teledisco.explorer.viewer.ViewerCacheManager.ensureLocalFile(app, f) { _, _, _ -> }
                    }
                    res.fold(
                        onSuccess = { local ->
                            val rel = f.path.removePrefix(basePrefix).ifBlank { f.name }
                            zipEntries += SharePackager.ZipSourceEntry(rel, local)
                        },
                        onFailure = { skipped += f.name },
                    )
                }
                if (zipEntries.isEmpty()) {
                    toast("Nenhum arquivo da pasta pôde ser incluído no ZIP.")
                    return@launch
                }
                val zipDir = File(app.cacheDir, "share_zip").apply { mkdirs() }
                val outZip = File(zipDir, "${folder.name}.zip")
                val result = withContext(Dispatchers.IO) {
                    SharePackager.buildZipFromFiles(
                        entries = zipEntries,
                        outputZip = outZip,
                        onProgress = { done, total, cur ->
                            opBusy.value = "Compactando ZIP (${done + 1}/$total): $cur"
                        },
                    )
                }
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", result.zipFile)
                openExternalEvents.tryEmit(uri to "application/zip")
                val totalSkipped = skipped.size + result.skippedErrors.size
                if (totalSkipped > 0) {
                    toast("ZIP criado com ${result.includedCount} arquivo(s); $totalSkipped ignorado(s).")
                }
            } catch (e: CancellationException) {
                toast("Geração do ZIP cancelada.")
                throw e
            } catch (e: Exception) {
                toast("Falha ao gerar ZIP: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                opBusy.value = null
            }
        }
    }

    fun retryDownload(id: Long) {
        if (downloads.retry(id)) startService()
    }

    fun pauseTransfer(id: Long) {
        downloads.pause(id)
    }

    fun prioritizeTransfer(id: Long) {
        downloads.prioritize(id)
        toast("Transferência marcada como prioritária.")
    }

    fun cancelAllTransfers() {
        downloads.cancelAll()
        toast("Cancelando transferências ativas…")
    }

    fun retryAllFailedTransfers() {
        val n = downloads.retryAllFailed()
        if (n > 0) {
            startService()
            toast("Retomando $n transferência(s) que falharam.")
        } else {
            toast("Nenhuma transferência com falha para repetir.")
        }
    }

    private fun startService() {
        ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
    }

    private fun startDownload(nodes: List<Node>, idx: TeleIndex, share: Boolean) {
        if (!tg.isDeviceOnline()) {
            toast("Sem internet no momento. Arquivos já em cache podem ser abertos diretamente.")
            return
        }
        val added = downloads.enqueue(nodes, idx, share)
        if (added > 0) {
            startService()
            toast(if (share) "Baixando para compartilhar…" else "$added arquivo(s) na fila · Downloads/TeleDrive")
        } else {
            toast("Esses arquivos já estão na fila.")
        }
    }

    // ---------- Escrita (renomear, apagar, nova pasta) ----------
    private fun filesUnder(nodes: List<Node>, idx: TeleIndex): List<Node> =
        nodes.flatMap { n -> if (!n.isDir) listOf(n) else filesUnder(idx.children[n.path].orEmpty(), idx) }

    /** (arquivos, mensagens no Telegram) que seriam apagados. */
    fun deleteInfo(nodes: List<Node>): Pair<Int, Int> {
        val idx = loaded ?: return 0 to 0
        val files = filesUnder(nodes, idx)
        return files.size to files.sumOf { it.parts.size }
    }

    private fun chatOf(p: com.teledisco.explorer.index.Part): Long? =
        p.channelId?.let { TdClient.chatIdOfChannel(it) } ?: tg.mainChatId

    private fun writeOp(label: String, block: suspend (json: String) -> Unit) {
        if (!tg.isDeviceOnline()) { toast("Sem conexão com a internet para alterar arquivos no Telegram."); return }
        if (opBusy.value != null) { toast("Aguarde a operação em andamento."); return }
        val loadedRev = loaded?.rev ?: return
        opBusy.value = label
        app.appScope.launch {
            var locked = false
            try {
                tg.indexMutex.lock()
                locked = true
                val latest = tg.fetchLatestIndexJson()
                if (JSONObject(latest).optLong("rev") != loadedRev) {
                    toast("O índice mudou em outro dispositivo. Atualizei a lista; tente de novo.")
                } else {
                    block(latest)
                    toast("Pronto.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Falhou: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                if (locked) tg.indexMutex.unlock()
                opBusy.value = null
                loadJob = null
                loadIndex(silent = true)
            }
        }
    }

    fun rename(n: Node, newName: String) {
        val idx = loaded ?: return
        val name = newName.trim()
        IndexEditor.validateName(name)?.let { toast(it); return }
        if (name == n.name) return
        val files = filesUnder(listOf(n), idx)
        val isRoot = n.isDir && parentOf(n.path) == "/"
        clearSelection()
        if (isRoot) {
            val chat = idx.channels[n.path.lowercase()]?.let { TdClient.chatIdOfChannel(it) }
            if (chat == null) { toast("Não achei o canal desta pasta no índice."); return }
            writeOp("Renomeando pasta…") { json ->
                val res = IndexEditor.renameRoot(json, n.path, name)
                tg.setChatTitle(chat, name)
                tg.publishIndex(res.json, res.newRev)
                app.appScope.launch { updateCaptions(files, res.moved) }
            }
            return
        }
        writeOp("Renomeando…") { json ->
            val res = IndexEditor.rename(json, n.path, name)
            tg.publishIndex(res.json, res.newRev)
            app.appScope.launch { updateCaptions(files, res.moved) }
        }
    }

    private suspend fun updateCaptions(files: List<Node>, moved: Map<String, String>) {
        var failed = 0
        for (f in files) {
            val np = moved[f.path] ?: continue
            f.parts.forEachIndexed { i, p ->
                val chat = chatOf(p)
                if (chat != null) {
                    val cap = "📁 $np" + if (f.parts.size > 1) " (parte ${i + 1}/${f.parts.size})" else ""
                    try { tg.editCaption(chat, p.msgId, cap) } catch (e: TdException) { failed++ }
                    delay(300)
                }
            }
        }
        if (failed > 0) toast("$failed legenda(s) não foram atualizadas no Telegram (o índice já está certo).")
    }

    fun deleteNodes(nodes: List<Node>) {
        val idx = loaded ?: return
        val roots = nodes.filter { it.isDir && parentOf(it.path) == "/" }
        clearSelection()
        val rootsWithChannels = roots.filter { idx.channels[it.path.lowercase()] != null }
        if (rootsWithChannels.isNotEmpty()) {
            if (nodes.size > 1) { toast("Apague pastas da raiz uma de cada vez."); return }
            val root = rootsWithChannels[0]
            val chat = TdClient.chatIdOfChannel(idx.channels[root.path.lowercase()]!!)
            writeOp("Apagando pasta e canal…") { json ->
                val res = IndexEditor.removeRoot(json, root.path)
                tg.publishIndex(res.json, res.newRev)
                tg.deleteChat(chat)
            }
            return
        }
        val files = filesUnder(nodes, idx)
        val label = if (nodes.size == 1) nodes[0].name else "${nodes.size} itens"
        val paths = nodes.map { it.path }
        writeOp("Movendo para a lixeira…") { json ->
            val res = IndexEditor.delete(json, paths)
            tg.publishIndex(res.json, res.newRev)
            if (files.isNotEmpty()) {
                TrashStore.add(label, files)
                trash.value = TrashStore.load()
            }
        }
    }

    private fun pruneNested(nodes: List<Node>): List<Node> {
        val sorted = nodes.sortedBy { it.path.length }
        val kept = ArrayList<Node>()
        for (n in sorted) {
            if (kept.none { k -> n.path == k.path || (k.isDir && n.path.startsWith("${k.path}/")) }) {
                kept += n
            }
        }
        return kept
    }

    fun startCopy(nodes: List<Node>) {
        val pruned = pruneNested(nodes.filter { it.path != "/" })
        if (pruned.isEmpty()) return
        clipboard.value = ClipboardState(pruned, isMove = false)
        clearSelection()
        openTab(Tab.FILES)
    }

    fun startMove(nodes: List<Node>) {
        val pruned = pruneNested(nodes.filter { it.path != "/" })
        if (pruned.isEmpty()) return
        clipboard.value = ClipboardState(pruned, isMove = true)
        clearSelection()
        openTab(Tab.FILES)
    }

    fun clearClipboard() { clipboard.value = null }

    fun pasteHere() {
        val clip = clipboard.value ?: return
        val destDir = path.value
        val idxSnapshot = loaded ?: return

        for (n in clip.nodes) {
            if (destDir == n.path || (n.isDir && destDir.startsWith("${n.path}/"))) {
                toast("Não é possível ${if (clip.isMove) "mover" else "copiar"} uma pasta para dentro dela mesma.")
                return
            }
        }
        val activeNodes = if (clip.isMove) {
            clip.nodes.filter { parentOf(it.path) != destDir }.also {
                if (it.isEmpty()) {
                    toast("Os itens já estão nesta pasta.")
                    clipboard.value = null
                    return
                }
            }
        } else clip.nodes

        val isMove = clip.isMove
        clipboard.value = null

        writeOp(if (isMove) "Movendo…" else "Copiando…") { json ->
            val idx = IndexParser.parse(json)
            val destChannelId = idx.channelFor(destDir)
            val destChatId = destChannelId?.let { TdClient.chatIdOfChannel(it) }
                ?: tg.mainChatId
                ?: throw IllegalStateException("Canal principal desconhecido.")

            val hasRoot = activeNodes.any { it.isDir && parentOf(it.path) == "/" }
            val sameChannel = activeNodes.all { n ->
                val fList = filesUnder(listOf(n), idx)
                idx.channelFor(n.path) == destChannelId &&
                    fList.all { f -> f.parts.all { p -> p.channelId == destChannelId } }
            }

            if (isMove && !hasRoot && sameChannel) {
                val res = IndexEditor.moveSameChannel(json, activeNodes.map { it.path }, destDir)
                tg.publishIndex(res.json, res.newRev)
                val movedFiles = filesUnder(activeNodes, idx)
                app.appScope.launch { updateCaptions(movedFiles, res.moved) }
                return@writeOp
            }

            // Cópia (mesmo canal ou entre canais) ou movimentação entre canais diferentes:
            val removeNonRoots = if (isMove) activeNodes.filterNot { it.isDir && parentOf(it.path) == "/" && idx.channels[it.path.lowercase()] != null }.map { it.path } else emptyList()
            val removeRoots = if (isMove) activeNodes.filter { it.isDir && parentOf(it.path) == "/" && idx.channels[it.path.lowercase()] != null }.map { it.path } else emptyList()

            val used = HashSet<String>(idx.nodes.keys.map { it.lowercase() })
            if (isMove) {
                for (n in activeNodes) {
                    idx.nodes.keys.filter { it == n.path || it.startsWith("${n.path}/") }
                        .forEach { used.remove(it.lowercase()) }
                }
            }

            val dirsToCreate = ArrayList<String>()
            val newFiles = ArrayList<NewFile>()
            val newCaptionTargets = ArrayList<Pair<Node, String>>()
            val oldMsgsToDelete = ArrayList<Pair<Long, Long>>()
            val oldRootChatsToDelete = ArrayList<Long>()

            fun collectDirs(srcDir: String, destTop: String) {
                dirsToCreate += destTop
                for (child in idx.children[srcDir].orEmpty()) {
                    if (child.isDir) collectDirs(child.path, destTop + child.path.substring(srcDir.length))
                }
            }

            for (src in activeNodes) {
                val destTop = IndexEditor.resolveUniqueDest(used, destDir, src.name, src.isDir)
                if (src.isDir) collectDirs(src.path, destTop)

                val subFiles = if (src.isDir) filesUnder(listOf(src), idx) else listOf(src)
                for (f in subFiles) {
                    val destFilePath = if (src.isDir) destTop + f.path.substring(src.path.length) else destTop
                    val newParts = ArrayList<NewPart>(f.parts.size)
                    // Agrupa partes contíguas pelo canal de origem mantendo a ordem exata
                    var i = 0
                    while (i < f.parts.size) {
                        val srcChat = f.parts[i].channelId?.let { TdClient.chatIdOfChannel(it) }
                            ?: tg.mainChatId
                            ?: throw IllegalStateException("Canal de origem desconhecido.")
                        val batchParts = ArrayList<com.teledisco.explorer.index.Part>()
                        while (i < f.parts.size) {
                            val pChat = f.parts[i].channelId?.let { TdClient.chatIdOfChannel(it) } ?: tg.mainChatId
                            if (pChat != srcChat) break
                            batchParts += f.parts[i]
                            i++
                        }
                        val copiedIds = tg.copyMessages(srcChat, destChatId, batchParts.map { it.msgId })
                        batchParts.forEachIndexed { idxPart, origPart ->
                            newParts += NewPart(copiedIds[idxPart], origPart.size, destChannelId)
                            if (isMove) oldMsgsToDelete += (srcChat to origPart.msgId)
                        }
                    }
                    newFiles += NewFile(destFilePath, f.size, newParts)
                    newCaptionTargets += Node(destFilePath, false, f.size, f.mtime, newParts.map { com.teledisco.explorer.index.Part(it.msgId, it.size, it.channelId) }) to destFilePath
                }

                if (isMove && src.isDir && parentOf(src.path) == "/") {
                    idx.channels[src.path.lowercase()]?.let { oldRootChatsToDelete += TdClient.chatIdOfChannel(it) }
                }
            }

            val res = IndexEditor.applyCopyOrCrossMove(
                json = json,
                newDirs = dirsToCreate,
                newFiles = newFiles,
                removePaths = removeNonRoots,
                removeRoots = removeRoots,
            )
            tg.publishIndex(res.json, res.newRev)

            // Atualiza legendas nas novas mensagens e limpa origem se foi movimentação entre canais
            app.appScope.launch {
                val movedMap = newCaptionTargets.associate { (node, pathKey) ->
                    node.path to (res.moved[pathKey] ?: pathKey)
                }
                updateCaptions(newCaptionTargets.map { it.first }, movedMap)
                if (isMove) {
                    oldMsgsToDelete.groupBy({ it.first }, { it.second }).forEach { (chat, ids) ->
                        if (chat !in oldRootChatsToDelete) runCatching { tg.deleteMessages(chat, ids) }
                    }
                    for (oldChat in oldRootChatsToDelete) {
                        runCatching { tg.deleteChat(oldChat) }
                    }
                }
            }
        }
    }

    fun createFolder(name: String) {
        val parent = path.value
        val n = name.trim()
        IndexEditor.validateName(n)?.let { toast(it); return }
        if (parent == "/") {
            writeOp("Criando pasta e canal…") { json ->
                val chat = tg.createChannel(n)
                val res = IndexEditor.addRootFolder(json, n, TdClient.channelIdOfChat(chat))
                tg.publishIndex(res.json, res.newRev)
            }
            return
        }
        writeOp("Criando pasta…") { json ->
            val res = IndexEditor.mkdir(json, parent, n)
            tg.publishIndex(res.json, res.newRev)
        }
    }

    // ---------- Primeiro uso ----------
    fun createMainChannel() {
        indexState.value = IndexState.Loading
        viewModelScope.launch {
            try {
                tg.bootstrapMainChannel()
                loadJob = null
                loadIndex()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                indexState.value = IndexState.Error(e.message ?: "Não consegui criar o canal.")
            }
        }
    }

    // ---------- Envio ----------
    fun upload(uris: List<Uri>) {
        uploadToDir(uris, path.value)
    }

    fun uploadToDir(uris: List<Uri>, dir: String) {
        if (!tg.isDeviceOnline()) { toast("Sem internet no momento para enviar arquivos."); return }
        val idx = loaded ?: return
        if (uris.isEmpty()) return
        val channelId = idx.channelFor(dir)
        val chat = channelId?.let { TdClient.chatIdOfChannel(it) }
        val n = downloads.enqueueUploads(uris, dir, chat, channelId, existingIndexPaths = idx.nodes.keys)
        incoming.value = emptyList()
        if (n > 0) {
            startService()
            toast("$n arquivo(s) na fila de envio.")
        } else {
            toast("Arquivo(s) já na fila de envio.")
        }
    }

    // ---------- Visualizador ----------
    fun openViewer(n: Node, list: List<Node>, startSlideshow: Boolean = false) {
        val media = list.filter { it.isPlayableMedia() }
        val i = media.indexOfFirst { it.path == n.path }
        if (i >= 0) viewer.value = ViewerState(media, i, startSlideshow)
    }

    fun openUniversalFile(n: Node, list: List<Node>, openConvert: Boolean = false) {
        if (n.isDir) return
        if (!openConvert && n.isPlayableMedia()) {
            val targetList = if (list.isEmpty()) listOf(n) else list
            openViewer(n, targetList)
        } else {
            universalViewer.value = com.teledisco.explorer.viewer.UniversalViewerTarget(
                node = n,
                openConvert = openConvert,
            )
        }
    }

    // ---------- Lixeira ----------
    private suspend fun deleteMessagesOf(files: List<Node>) {
        files.flatMap { it.parts }.groupBy { chatOf(it) }.forEach { (chat, parts) ->
            if (chat != null) tg.deleteMessages(chat, parts.map { it.msgId })
        }
    }

    fun restoreTrash(e: TrashEntry) {
        writeOp("Restaurando…") { json ->
            val nf = e.files.map { f -> NewFile(f.path, f.size, f.parts.map { NewPart(it.msgId, it.size, it.channelId) }) }
            val res = IndexEditor.addFiles(json, nf)
            tg.publishIndex(res.json, res.newRev)
            TrashStore.remove(e.id)
            trash.value = TrashStore.load()
        }
    }

    fun purgeTrash(e: TrashEntry) {
        app.appScope.launch {
            try {
                deleteMessagesOf(e.files)
                TrashStore.remove(e.id)
                trash.value = TrashStore.load()
                toast("Apagado de vez.")
            } catch (ex: Exception) {
                toast("Falhou: ${ex.message}")
            }
        }
    }

    private fun purgeExpiredTrash() {
        val days = AppPrefsStore.state.value.trashRetentionDays
        val old = TrashStore.expired(days)
        if (old.isEmpty()) return
        app.appScope.launch {
            for (e in old) {
                try {
                    deleteMessagesOf(e.files)
                    TrashStore.remove(e.id)
                } catch (_: Exception) {
                }
            }
            trash.value = TrashStore.load()
        }
    }

    fun purgeTrashMany(entries: List<TrashEntry>) {
        if (entries.isEmpty()) return
        app.appScope.launch {
            var ok = 0
            val removedIds = HashSet<Long>()
            for (e in entries) {
                try {
                    deleteMessagesOf(e.files)
                    removedIds += e.id
                    ok++
                } catch (_: Exception) {
                }
            }
            if (removedIds.isNotEmpty()) {
                TrashStore.removeMany(removedIds)
                trash.value = TrashStore.load()
            }
            toast("$ok item(ns) apagado(s) definitivamente.")
        }
    }

    fun emptyTrash() {
        purgeTrashMany(trash.value)
    }

    fun clearTelegramCache() {
        app.appScope.launch {
            try {
                ThumbLoader.clear()
                tg.clearCache()
                localCacheBytes.value = tg.localCacheBytes()
                toast("Arquivos temporários apagados.")
            } catch (ex: Exception) {
                toast("Falhou: ${ex.message}")
            }
        }
    }

    fun forceDownloadThumbs(targetNodes: List<Node>? = null, scopeLabel: String = "disco") {
        if (thumbJob?.isActive == true) {
            thumbJob?.cancel()
            thumbProgress.value = thumbProgress.value.copy(active = false)
            toast("Download de miniaturas cancelado.")
            return
        }
        val idx = loaded ?: run {
            toast("Aguarde o carregamento do índice.")
            return
        }
        val mediaNodes = (targetNodes ?: idx.nodes.values.toList())
            .filter { it.isMedia() && it.parts.isNotEmpty() }
            .distinctBy { it.path }
        if (mediaNodes.isEmpty()) {
            toast("Nenhuma imagem ou vídeo encontrado neste $scopeLabel.")
            return
        }

        ThumbLoader.clearFailed()
        thumbJob = app.appScope.launch {
            var done = 0
            var ok = 0
            var fail = 0
            val total = mediaNodes.size
            thumbProgress.value = ThumbSyncProgress(active = true, done = 0, total = total, ok = 0, failed = 0)
            toast("Baixando $total miniatura(s) em segundo plano…")
            try {
                for (n in mediaNodes) {
                    val alreadyDisk = ThumbLoader.peek(n.path) != null || ThumbLoader.hasCachedDisk(n)
                    val bmp = try {
                        ThumbLoader.load(n, force = !alreadyDisk)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    done++
                    if (bmp != null) ok++ else fail++
                    thumbProgress.value = ThumbSyncProgress(active = true, done = done, total = total, ok = ok, failed = fail)
                    if (!alreadyDisk) delay(120)
                }
                ThumbLoader.clearFailed()
                toast("Miniaturas: $ok baixada(s)" + if (fail > 0) ", $fail sem prévia." else ".")
            } catch (e: CancellationException) {
                throw e
            } finally {
                thumbProgress.value = ThumbSyncProgress(active = false, done = done, total = total, ok = ok, failed = fail)
            }
        }
    }

    fun onAppResumed() {
        refreshBackupAndStorageStatus()
        localCacheBytes.value = tg.localCacheBytes()
        if (userPrefs.value.hasAppLock && lockBackgroundAtMs > 0L && System.currentTimeMillis() - lockBackgroundAtMs > 15_000L) {
            appLocked.value = true
        }
        lockBackgroundAtMs = 0L
        val now = System.currentTimeMillis()
        if (auth.value is TdClient.Auth.Ready &&
            !tg.indexMutex.isLocked &&
            opBusy.value == null &&
            loadJob?.isActive != true &&
            now - lastIndexSyncAtMs > 15_000L
        ) {
            loadIndex(silent = true)
        }
    }

    fun onAppStopped() {
        if (userPrefs.value.hasAppLock) {
            lockBackgroundAtMs = System.currentTimeMillis()
        }
    }

    fun unlockWithPin(pin: String): Boolean {
        val ok = AppPrefsStore.verifyPin(pin)
        if (ok) appLocked.value = false
        return ok
    }

    fun unlockByBiometric() {
        appLocked.value = false
    }

    fun setAppPin(pin: String?) {
        val hash = pin?.trim()?.takeIf { it.isNotEmpty() }?.let { AppPrefsStore.hashPin(it) }
        AppPrefsStore.update {
            it.copy(pinHash = hash, biometricEnabled = if (hash == null) false else it.biometricEnabled)
        }
        toast(if (hash != null) "PIN configurado com sucesso." else "Bloqueio por PIN removido.")
    }

    fun setBiometricLock(enabled: Boolean) {
        AppPrefsStore.update { it.copy(biometricEnabled = enabled) }
        toast(if (enabled) "Desbloqueio por biometria ativado." else "Biometria desativada.")
    }

    // ---------- Favoritos, Atalhos, Ocultos & Links ----------
    fun toggleFavorite(path: String) {
        AppPrefsStore.update {
            val next = if (path in it.favoritePaths) it.favoritePaths - path else it.favoritePaths + path
            it.copy(favoritePaths = next)
        }
    }

    fun toggleFolderShortcut(path: String) {
        AppPrefsStore.update {
            val next = if (path in it.folderShortcuts) it.folderShortcuts - path else it.folderShortcuts + path
            it.copy(folderShortcuts = next)
        }
    }

    fun toggleFavoriteAlbum(albumKey: String) {
        AppPrefsStore.update {
            val next = if (albumKey in it.favoriteAlbums) it.favoriteAlbums - albumKey else it.favoriteAlbums + albumKey
            it.copy(favoriteAlbums = next)
        }
    }

    fun toggleHidden(path: String) {
        AppPrefsStore.update {
            val next = if (path in it.hiddenPaths) it.hiddenPaths - path else it.hiddenPaths + path
            it.copy(hiddenPaths = next)
        }
    }

    fun setShowHiddenFiles(show: Boolean) {
        AppPrefsStore.update { it.copy(showHiddenFiles = show) }
    }

    fun copyTelegramReference(n: Node) {
        val part = n.parts.firstOrNull()
        val chat = part?.let { chatOf(it) }
        val text = buildString {
            append(n.name).append(" (").append(n.path).append(")")
            if (part != null && chat != null) {
                append("\n").append(TdClient.buildTelegramLink(chat, part.msgId))
            }
        }
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("TeleDrive", text))
        toast("Referência / link copiado para a área de transferência.")
    }

    suspend fun listShareableTelegramChats(): List<TdClient.TelegramChatTarget> =
        if (tg.isTdlibOffline()) emptyList() else tg.listShareableChats()

    fun forwardToTelegramChat(n: Node, targetChatId: Long, targetTitle: String) {
        if (n.isDir || n.parts.isEmpty()) { toast("Escolha um arquivo válido para enviar."); return }
        if (!tg.isDeviceOnline()) { toast("Sem internet para encaminhar no Telegram."); return }
        opBusy.value = "Encaminhando para $targetTitle…"
        app.appScope.launch {
            try {
                n.parts.groupBy { chatOf(it) }.forEach { (srcChat, parts) ->
                    if (srcChat != null) {
                        tg.copyMessages(srcChat, targetChatId, parts.map { it.msgId })
                    }
                }
                toast("Enviado para $targetTitle.")
            } catch (e: Exception) {
                toast("Falha ao encaminhar: ${e.message}")
            } finally {
                opBusy.value = null
            }
        }
    }

    val openExternalEvents = kotlinx.coroutines.flow.MutableSharedFlow<Pair<Uri, String>>(extraBufferCapacity = 4)

    fun openWithExternalApp(n: Node) {
        if (n.isDir) return
        val existingDl = downloads.items.value
            .lastOrNull { it.node.path == n.path && it.status == DlStatus.DONE && it.uri != null }
            ?.uri
        if (existingDl != null) {
            openExternalEvents.tryEmit(Uri.parse(existingDl) to mimeOf(n.name))
            return
        }
        val part = n.parts.singleOrNull()
        if (part == null) {
            toast("Arquivo dividido em partes: toque em Baixar primeiro.")
            return
        }
        val chat = chatOf(part)
        if (chat == null) {
            toast("Canal desconhecido.")
            return
        }
        opBusy.value = "Preparando ${n.name}…"
        app.appScope.launch {
            try {
                val f = tg.partFile(chat, part.msgId)
                val readyPath = f.local.path?.takeIf { f.local.isDownloadingCompleted && it.isNotEmpty() }
                    ?: run {
                        if (!tg.isDeviceOnline()) throw IllegalStateException("Sem internet e arquivo fora do cache.")
                        val done = tg.download(f.id, priority = 28, timeoutMs = 120_000L)
                        done.local.path?.takeIf { done.local.isDownloadingCompleted && it.isNotEmpty() }
                            ?: throw IllegalStateException("Falha ao preparar o arquivo.")
                    }
                val dstDir = File(app.cacheDir, "open_ext").also { it.mkdirs() }
                val dstFile = File(dstDir, n.name)
                withContext(Dispatchers.IO) { File(readyPath).copyTo(dstFile, overwrite = true) }
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", dstFile)
                openExternalEvents.tryEmit(uri to mimeOf(n.name))
            } catch (e: Exception) {
                toast("Não consegui abrir: ${e.message}")
            } finally {
                opBusy.value = null
            }
        }
    }

    // ---------- Duplicados, Versões, Auditoria & Exportação ----------
    data class DuplicateGroup(val reason: String, val size: Long, val nodes: List<Node>)

    fun findDuplicatesInIndex(): List<DuplicateGroup> {
        val idx = loaded ?: return emptyList()
        val files = idx.nodes.values.filter { !it.isDir && it.size > 0L }
        val groups = ArrayList<DuplicateGroup>()
        val usedPaths = HashSet<String>()

        // 1. Por SHA-256 confirmado no histórico do backup
        val byTargetPath = backup.listConfirmedEntries().associateBy { it.targetPath }
        val byHash = files.mapNotNull { n ->
            val sha = byTargetPath[n.path]?.sha256 ?: return@mapNotNull null
            sha to n
        }.groupBy({ it.first }, { it.second }).filter { it.value.size > 1 }
        for ((sha, list) in byHash) {
            groups += DuplicateGroup("SHA-256 idêntico (${sha.take(8)}…)", list.first().size, list)
            list.forEach { usedPaths += it.path }
        }

        // 2. Por mesmo nome e mesmo tamanho no índice
        val remaining = files.filter { it.path !in usedPaths }
        val byNameSize = remaining.groupBy { it.name.lowercase() to it.size }.filter { it.value.size > 1 }
        for ((pair, list) in byNameSize) {
            groups += DuplicateGroup("Mesmo nome e tamanho (${pair.first})", pair.second, list)
        }
        return groups.sortedByDescending { it.size * it.nodes.size }
    }

    fun versionsFor(n: Node): List<BackupFileVersion> =
        backup.listConfirmedEntries().firstOrNull { it.targetPath == n.path }?.previousVersions.orEmpty()

    fun downloadVersion(n: Node, v: BackupFileVersion) {
        val idx = loaded ?: return
        val fakeNode = Node(
            path = n.path.substringBeforeLast('.') + "_v" + fmtDate(v.mtimeMs).replace('/', '-') + "." + n.ext(),
            isDir = false,
            size = v.size,
            mtime = v.mtimeMs,
            parts = v.partMsgIds.mapIndexed { i, id ->
                com.teledisco.explorer.index.Part(id, v.partSizes.getOrElse(i) { v.size }, v.chatId?.let { TdClient.channelIdOfChat(it) })
            },
        )
        startDownload(listOf(fakeNode), idx, false)
    }

    suspend fun runRemoteAvailabilityAudit(): String {
        val idx = loaded ?: return "Carregue o índice primeiro."
        if (!tg.isDeviceOnline()) return "Sem conexão com a internet."
        val sample = idx.nodes.values
            .filter { !it.isDir && it.parts.isNotEmpty() }
            .take(40)
            .mapNotNull { n ->
                val p = n.parts.first()
                val chat = chatOf(p) ?: return@mapNotNull null
                chat to p.msgId
            }
        val missing = tg.checkMessagesAvailable(sample)
        downloads.remoteAuditRecorded(missing.size)
        return if (missing.isEmpty()) {
            "Verificação remota: ${sample.size} arquivo(s) íntegros no Telegram."
        } else {
            "Atenção: ${missing.size} de ${sample.size} arquivo(s) verificados não estão mais acessíveis no Telegram."
        }
    }

    suspend fun runLocalRemoteComparison(): BackupManager.LocalRemoteDiffReport? {
        val json = tg.loadCachedIndexJson() ?: return null
        return backup.compareLocalWithRemote(json)
    }

    fun exportIndexToUri(uri: Uri) {
        val json = tg.loadCachedIndexJson() ?: run { toast("Índice ainda não carregado."); return }
        app.appScope.launch(Dispatchers.IO) {
            runCatching {
                app.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                toast("Catálogo exportado com sucesso.")
            }.onFailure { toast("Erro ao exportar: ${it.message}") }
        }
    }

    fun exportFoldersToUri(uri: Uri) {
        val json = tg.loadCachedIndexJson() ?: run { toast("Índice ainda não carregado."); return }
        app.appScope.launch(Dispatchers.IO) {
            runCatching {
                val out = IndexEditor.exportFolderStructure(json)
                app.contentResolver.openOutputStream(uri)?.use { it.write(out.toByteArray(Charsets.UTF_8)) }
                toast("Estrutura de pastas exportada.")
            }.onFailure { toast("Erro ao exportar pastas: ${it.message}") }
        }
    }

    fun importCatalogOrFoldersFromUri(uri: Uri, foldersOnly: Boolean) {
        app.appScope.launch {
            val raw = withContext(Dispatchers.IO) {
                app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readText()
            } ?: run { toast("Não foi possível ler o arquivo selecionado."); return@launch }

            if (foldersOnly) {
                writeOp("Importando estrutura de pastas…") { latest ->
                    val res = IndexEditor.importFolderStructure(latest, raw)
                    tg.publishIndex(res.json, res.newRev)
                }
            } else {
                writeOp("Restaurando catálogo…") { latest ->
                    val imported = IndexParser.parse(raw)
                    val cur = IndexParser.parse(latest)
                    val newFiles = imported.nodes.values.filter { !it.isDir && it.path !in cur.nodes && it.parts.isNotEmpty() }
                        .map { n -> NewFile(n.path, n.size, n.parts.map { NewPart(it.msgId, it.size, it.channelId) }) }
                    val afterDirs = IndexEditor.importFolderStructure(latest, raw)
                    val res = if (newFiles.isNotEmpty()) IndexEditor.addFiles(afterDirs.json, newFiles) else afterDirs
                    tg.publishIndex(res.json, res.newRev)
                }
            }
        }
    }

    fun shareSupportLogs() {
        app.appScope.launch(Dispatchers.IO) {
            runCatching {
                val dir = File(app.cacheDir, "logs_export").also { it.mkdirs() }
                val f = File(dir, "teledrive_suporte.txt")
                val header = buildString {
                    appendLine("TeleDrive v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MODEL}")
                    appendLine("Cache local: ${com.teledisco.explorer.ui.fmtSize(tg.localCacheBytes())}")
                    appendLine("Offline: ${offlineMode.value}")
                    appendLine("---")
                }
                f.writeText(header + AppLogger.readAll(), Charsets.UTF_8)
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", f)
                openExternalEvents.tryEmit(uri to "text/plain")
            }.onFailure { toast("Falha ao exportar logs: ${it.message}") }
        }
    }

    // ---------- Preferências & Backup Extras ----------
    fun setAccent(preset: AccentPreset) = AppPrefsStore.update { it.copy(accentPreset = preset) }
    fun setListDensity(d: ListDensity) = AppPrefsStore.update { it.copy(listDensity = d) }
    fun setThumbSize(t: ThumbSizePreset) = AppPrefsStore.update { it.copy(thumbSize = t) }
    fun setDefaultSort(s: SortMode) {
        sort.value = s
        AppPrefsStore.update { it.copy(defaultSort = s) }
    }
    fun setDefaultGrid(g: Boolean) {
        grid.value = g
        AppPrefsStore.update { it.copy(defaultGrid = g) }
    }
    fun setStartTab(s: StartTabOption) = AppPrefsStore.update { it.copy(startTab = s) }
    fun setAnimationsEnabled(v: Boolean) = AppPrefsStore.update { it.copy(animationsEnabled = v) }
    fun setHapticsEnabled(v: Boolean) = AppPrefsStore.update { it.copy(hapticsEnabled = v) }
    fun setHideSecondaryInfo(v: Boolean) = AppPrefsStore.update { it.copy(hideSecondaryInfo = v) }
    fun setMaxConcurrentUploads(n: Int) {
        val clamped = n.coerceIn(1, 7)
        AppPrefsStore.update { it.copy(maxConcurrentUploads = clamped) }
        tg.setUploadConcurrencyLimit(clamped)
        downloads.wakeQueues()
    }
    fun setMaxConcurrentDownloads(n: Int) {
        AppPrefsStore.update { it.copy(maxConcurrentDownloads = n.coerceIn(1, 3)) }
        downloads.wakeQueues()
    }
    fun setSpeedLimitKbps(kbps: Int) = AppPrefsStore.update { it.copy(speedLimitKbps = kbps.coerceAtLeast(0)) }
    fun setTrashRetentionDays(days: Int) = AppPrefsStore.update { it.copy(trashRetentionDays = days.coerceIn(1, 365)) }
    fun setBackgroundIndexingEnabled(v: Boolean) = AppPrefsStore.update { it.copy(backgroundIndexingEnabled = v) }
    fun setRemoteAvailabilityCheckEnabled(v: Boolean) = AppPrefsStore.update { it.copy(remoteAvailabilityCheckEnabled = v) }

    fun updateBackupSchedule(days: Set<Int>, useWindow: Boolean, startHour: Int, endHour: Int) {
        BackupStore.update {
            it.copy(
                allowedDays = days.ifEmpty { BackupSettings.ALL_DAYS },
                useScheduleWindow = useWindow,
                windowStartHour = startHour.coerceIn(0, 23),
                windowEndHour = endHour.coerceIn(0, 23),
            )
        }
        backup.scheduleOrCancel()
    }

    fun updateBackupFilters(excludedExtsRaw: String, minBytes: Long, maxBytes: Long, keepRemoteOnDelete: Boolean) {
        val exts = excludedExtsRaw.split(',', ';', ' ')
            .map { it.trim().trimStart('.').lowercase() }
            .filter { it.isNotBlank() }
            .toSet()
        BackupStore.update {
            it.copy(
                excludedExtensions = exts,
                minFileSizeBytes = minBytes.coerceAtLeast(0L),
                maxFileSizeBytes = maxBytes.coerceAtLeast(0L),
                keepRemoteOnLocalDelete = keepRemoteOnDelete,
            )
        }
        toast("Filtros de backup salvos.")
    }

    // ---------- Backup automático & Gerenciamento ----------
    fun refreshBackupAndStorageStatus() {
        BackupStore.refreshFolderStatuses(app)
        localStorageStatus.value = LocalStorageConfig.inspectStatus(app)
        storagePermissions.value = StoragePermissions.inspect(app)
    }

    fun openAllFilesSettings() {
        StoragePermissions.openAllFilesSettings(app)
    }

    fun telegramFolderPaths(): List<String> {
        val idx = loaded ?: return listOf("/")
        val dirs = idx.nodes.values
            .filter { it.isDir && it.path != "/" }
            .map { it.path }
            .sortedBy { it.lowercase() }
        return listOf("/") + dirs
    }

    fun setBackupEnabled(enabled: Boolean) {
        BackupStore.update { it.copy(enabled = enabled, onboarded = true) }
        backup.scheduleOrCancel()
        if (enabled && backupSettings.value.sourceFolders.isNotEmpty() && !backup.engine.isRunning()) {
            runBackupNow()
        }
    }

    fun setBackupNetMode(mode: BackupNetMode) {
        BackupStore.update { it.copy(netMode = mode) }
        backup.scheduleOrCancel()
    }

    fun addSourceFolder(uri: Uri, customTelegramDest: String? = null) {
        val added = BackupStore.addSourceFolder(app, uri, customTelegramDest)
        if (added != null) {
            toast("Pasta \"${added.label}\" → Telegram \"${added.telegramDestDir}\".")
        }
    }

    fun setSourceFolderTelegramDest(uri: String, destDir: String) {
        BackupStore.setSourceFolderTelegramDest(app, uri, destDir)
        toast("Destino no Telegram atualizado para: ${BackupStore.normalizeTelegramDir(destDir)}")
    }

    fun setDefaultTelegramDest(destDir: String) {
        val norm = BackupStore.normalizeTelegramDir(destDir)
        BackupStore.setDefaultTelegramDest(norm)
        toast("Destino padrão no Telegram: $norm")
    }

    fun setSourceFolderDeleteAfterBackup(uri: String, enabled: Boolean) {
        BackupStore.setSourceFolderDeleteAfterBackup(uri, enabled)
        toast(
            if (enabled) "Arquivos desta pasta serão apagados do aparelho somente após confirmação do backup."
            else "Arquivos locais desta pasta serão preservados após o backup.",
        )
    }

    fun removeSourceFolder(uri: String) {
        BackupStore.removeSourceFolder(app, uri)
        toast("Pasta removida das origens (arquivos já no Telegram permanecem salvos).")
    }

    fun setLocalDestinationFolder(uri: Uri) {
        val status = LocalStorageConfig.setCustomDestination(app, uri)
        localStorageStatus.value = status
        if (status.accessible) {
            toast("Destino local alterado para: ${status.label}")
        } else {
            toast("Não foi possível usar este destino: ${status.detail}")
        }
    }

    fun restoreDefaultLocalDestination() {
        LocalStorageConfig.restoreDefault()
        localStorageStatus.value = LocalStorageConfig.inspectStatus(app)
        toast("Destino local restaurado para Downloads/TeleDrive.")
    }

    fun runBackupNow() {
        app.appScope.launch {
            val msg = backup.runBackupNow(manual = true)
            toast(msg)
        }
    }

    fun pauseBackup() {
        backup.pauseBackup()
        toast("Pausando o backup ao concluir a parte atual…")
    }

    fun resumeBackup() {
        app.appScope.launch {
            val msg = backup.runBackupNow(manual = true)
            toast(msg)
        }
    }

    fun finishBackupOnboarding(openManager: Boolean) {
        BackupStore.update { it.copy(onboarded = true) }
        if (openManager) {
            openTab(Tab.SETTINGS)
            settingsPage.value = "backup"
        }
    }
}
