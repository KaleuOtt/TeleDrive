package com.teledisco.explorer.tg

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.teledisco.explorer.BuildConfig
import com.teledisco.explorer.backup.ChannelMessageRecord
import com.teledisco.explorer.backup.UploadedPartInfo
import com.teledisco.explorer.index.IndexEditor
import com.teledisco.explorer.index.IndexParser
import com.teledisco.explorer.index.NewFile
import com.teledisco.explorer.index.NewPart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

class TdException(val code: Int, message: String) : Exception(message)

/** O canal "TeleDrive" não existe nesta conta. */
class ChannelMissingException : Exception("Canal \"TeleDrive\" não encontrado nesta conta.")

/** Camada fina sobre o TDLib (biblioteca oficial do Telegram). */
class TdClient(private val ctx: Context) {

    sealed interface Auth {
        data object Loading : Auth
        data object NeedPhone : Auth
        data object NeedCode : Auth
        data class NeedPassword(val hint: String) : Auth
        data object Ready : Auth
        data object Closed : Auth
        data class Unsupported(val state: String) : Auth
    }

    val auth = MutableStateFlow<Auth>(Auth.Loading)
    val connectionState = MutableStateFlow<TdApi.ConnectionState?>(null)

    /** Atualizações de arquivos (progresso de download/upload). */
    val fileUpdates = MutableSharedFlow<TdApi.File>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Dispara quando outro dispositivo altera o índice no canal. */
    val remoteIndexUpdates = MutableSharedFlow<Unit>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val sendWaiters = ConcurrentHashMap<Long, CompletableDeferred<Long>>()
    private val earlySendResults = ConcurrentHashMap<Long, Result<Long>>()
    private val earlySendOrder = ConcurrentLinkedQueue<Long>()
    private val ownPublishedMsgIds = ConcurrentHashMap.newKeySet<Long>()
    private val ownPublishedOrder = ConcurrentLinkedQueue<Long>()

    /** Controle separado de ritmo e flood por tipo de operação (escrita, fixação e leitura). */
    private val writePaceMutex = Mutex()
    private val pinPaceMutex = Mutex()
    private val mainChannelMutex = Mutex()
    private val uploadGateMutex = Mutex()

    @Volatile
    private var lastWriteAtMs = 0L
    @Volatile
    private var lastPinAtMs = 0L
    @Volatile
    private var writeFloodUntilMs = 0L
    @Volatile
    private var pinFloodUntilMs = 0L
    @Volatile
    private var readFloodUntilMs = 0L

    private var activeUploads = 0
    @Volatile
    private var configuredUploadLimit = DEFAULT_UPLOAD_CONCURRENCY
    private var currentUploadCap = DEFAULT_UPLOAD_CONCURRENCY
    private var lastUploadFloodAtMs = 0L
    private var cleanUploadsSinceFlood = 0

    fun setUploadConcurrencyLimit(limit: Int) {
        val clamped = limit.coerceIn(1, DEFAULT_UPLOAD_CONCURRENCY)
        configuredUploadLimit = clamped
        if (currentUploadCap > clamped || System.currentTimeMillis() - lastUploadFloodAtMs > 25_000L) {
            currentUploadCap = clamped
        }
    }

    private val offlinePrefs = ctx.getSharedPreferences("td_index_cache", Context.MODE_PRIVATE)
    private val diskIndexFile = File(com.teledisco.explorer.CatalogStorageMigrator.catalogDir(ctx.filesDir), "cached_index_v1.json")

    @Volatile
    private var cachedIndexMsgId = offlinePrefs.getLong("cached_index_msg_id", 0L)
    @Volatile
    private var cachedIndexJson: String? = null

    /** Chat id do canal principal "TeleDrive". */
    @Volatile
    var mainChatId: Long? = offlinePrefs.getLong("main_chat_id", 0L).takeIf { it != 0L }
        private set

    /** Serializa toda gravação do índice (edições, uploads, lixeira). */
    val indexMutex = Mutex()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val authEvents = Channel<TdApi.AuthorizationState>(Channel.UNLIMITED)
    private val client: Client

    init {
        try {
            Client.execute(TdApi.SetLogVerbosityLevel(1))
        } catch (_: Throwable) {
        }
        loadCachedIndexJson()
        client = Client.create({ obj -> onUpdate(obj) }, null, null)
        scope.launch { for (s in authEvents) handleAuth(s) }
    }

    private fun saveMainChatId(id: Long) {
        mainChatId = id
        offlinePrefs.edit().putLong("main_chat_id", id).apply()
    }

    private fun saveIndexToDiskCache(msgId: Long, json: String) {
        if (json.isBlank()) return
        cachedIndexMsgId = msgId
        cachedIndexJson = json
        runCatching {
            val parent = diskIndexFile.parentFile ?: ctx.filesDir
            parent.mkdirs()
            val tmp = File(parent, "cached_index_v1.json.tmp")
            tmp.writeText(json, Charsets.UTF_8)
            if (!tmp.renameTo(diskIndexFile)) {
                diskIndexFile.writeText(json, Charsets.UTF_8)
                tmp.delete()
            }
            offlinePrefs.edit().putLong("cached_index_msg_id", msgId).apply()
        }
    }

    fun loadCachedIndexJson(): String? {
        cachedIndexJson?.let { return it }
        if (!diskIndexFile.exists() || diskIndexFile.length() == 0L) return null
        val text = runCatching { diskIndexFile.readText(Charsets.UTF_8) }.getOrNull()
            ?.takeIf { it.trimStart().startsWith("{") }
            ?: return null
        cachedIndexJson = text
        return text
    }

    fun isDeviceOnline(): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun isTdlibOffline(): Boolean {
        val st = connectionState.value
        return !isDeviceOnline() || st is TdApi.ConnectionStateWaitingForNetwork
    }

    private fun clearLocalIndexCache() {
        mainChatId = null
        cachedIndexMsgId = 0L
        cachedIndexJson = null
        runCatching { diskIndexFile.delete() }
        offlinePrefs.edit().clear().apply()
    }

    private fun recordEarlySendResult(oldMessageId: Long, result: Result<Long>) {
        earlySendResults[oldMessageId] = result
        earlySendOrder.add(oldMessageId)
        while (earlySendOrder.size > 256) {
            earlySendOrder.poll()?.let { earlySendResults.remove(it) }
        }
    }

    private fun markOwnPublishedMsg(msgId: Long) {
        if (msgId == 0L) return
        if (ownPublishedMsgIds.add(msgId)) {
            ownPublishedOrder.add(msgId)
            while (ownPublishedOrder.size > 128) {
                ownPublishedOrder.poll()?.let { ownPublishedMsgIds.remove(it) }
            }
        }
    }

    private fun onUpdate(obj: TdApi.Object) {
        when (obj) {
            is TdApi.UpdateAuthorizationState -> authEvents.trySend(obj.authorizationState)
            is TdApi.UpdateConnectionState -> connectionState.value = obj.state
            is TdApi.UpdateFile -> fileUpdates.tryEmit(obj.file)
            is TdApi.UpdateMessageSendSucceeded -> {
                val waiter = sendWaiters.remove(obj.oldMessageId)
                if (waiter != null) waiter.complete(obj.message.id)
                else recordEarlySendResult(obj.oldMessageId, Result.success(obj.message.id))
            }
            is TdApi.UpdateMessageSendFailed -> {
                val code = obj.error?.code ?: 0
                val msg = obj.error?.message ?: "O Telegram recusou o envio."
                parseRetryAfterSec(msg)?.let { sec -> noteWriteFloodWait(sec) }
                val ex = TdException(code, msg)
                val waiter = sendWaiters.remove(obj.oldMessageId)
                if (waiter != null) waiter.completeExceptionally(ex)
                else recordEarlySendResult(obj.oldMessageId, Result.failure(ex))
            }
            is TdApi.UpdateNewMessage -> {
                val m = obj.message
                val mainId = mainChatId
                if (mainId != null && m.chatId == mainId && isIndexMessage(m) && m.id !in ownPublishedMsgIds) {
                    remoteIndexUpdates.tryEmit(Unit)
                }
            }
            is TdApi.UpdateMessageIsPinned -> {
                val mainId = mainChatId
                if (mainId != null && obj.chatId == mainId && obj.isPinned && obj.messageId != 0L && obj.messageId !in ownPublishedMsgIds) {
                    remoteIndexUpdates.tryEmit(Unit)
                }
            }
            else -> Unit
        }
    }

    private fun handleAuth(s: TdApi.AuthorizationState) {
        when (s) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> sendParameters()
            is TdApi.AuthorizationStateWaitPhoneNumber -> auth.value = Auth.NeedPhone
            is TdApi.AuthorizationStateWaitCode -> auth.value = Auth.NeedCode
            is TdApi.AuthorizationStateWaitPassword -> auth.value = Auth.NeedPassword(s.passwordHint ?: "")
            is TdApi.AuthorizationStateReady -> auth.value = Auth.Ready
            is TdApi.AuthorizationStateLoggingOut,
            is TdApi.AuthorizationStateClosing,
            is TdApi.AuthorizationStateClosed -> auth.value = Auth.Closed
            else -> auth.value = Auth.Unsupported(s.javaClass.simpleName)
        }
    }

    private fun sendParameters() {
        val p = TdApi.SetTdlibParameters()
        p.databaseDirectory = File(ctx.filesDir, "tdlib").absolutePath
        p.filesDirectory = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "td-files").absolutePath
        p.databaseEncryptionKey = ByteArray(0)
        p.useFileDatabase = true
        p.useChatInfoDatabase = true
        p.useMessageDatabase = true
        p.useSecretChats = false
        p.apiId = BuildConfig.TG_API_ID
        p.apiHash = BuildConfig.TG_API_HASH
        p.systemLanguageCode = "pt-BR"
        p.deviceModel = Build.MODEL
        p.systemVersion = Build.VERSION.RELEASE
        p.applicationVersion = BuildConfig.VERSION_NAME
        client.send(p) { }
    }

    private fun parseRetryAfterSec(msg: String?): Long? = parseFloodWaitSeconds(msg)

    private fun isFloodError(code: Int, msg: String?): Boolean {
        if (code == 429) return true
        val m = msg.orEmpty()
        return m.contains("Too Many Requests", ignoreCase = true) ||
            m.contains("FLOOD_WAIT", ignoreCase = true)
    }

    private fun noteWriteFloodWait(sec: Long) {
        val now = System.currentTimeMillis()
        val until = now + (sec + 1L).coerceIn(1L, 300L) * 1000L
        if (until > writeFloodUntilMs) writeFloodUntilMs = until
        lastUploadFloodAtMs = now
        cleanUploadsSinceFlood = 0
        currentUploadCap = if (sec >= 15L) 1 else 2
    }

    private fun notePinFloodWait(sec: Long) {
        val until = System.currentTimeMillis() + (sec + 1L).coerceIn(1L, 300L) * 1000L
        if (until > pinFloodUntilMs) pinFloodUntilMs = until
    }

    private fun noteReadFloodWait(sec: Long) {
        val until = System.currentTimeMillis() + (sec + 1L).coerceIn(1L, 45L) * 1000L
        if (until > readFloodUntilMs) readFloodUntilMs = until
    }

    private suspend fun paceWriteRequest(minGapMs: Long = 1_100L) {
        writePaceMutex.lock()
        try {
            val now = System.currentTimeMillis()
            val waitFlood = (writeFloodUntilMs - now).coerceAtLeast(0L)
            val waitGap = (lastWriteAtMs + minGapMs - now).coerceAtLeast(0L)
            val waitMs = maxOf(waitFlood, waitGap)
            if (waitMs > 0L) delay(waitMs)
            lastWriteAtMs = System.currentTimeMillis()
        } finally {
            writePaceMutex.unlock()
        }
    }

    private suspend fun pacePinRequest(minGapMs: Long = 2_000L) {
        pinPaceMutex.lock()
        try {
            val now = System.currentTimeMillis()
            val waitFlood = (pinFloodUntilMs - now).coerceAtLeast(0L)
            val waitGap = (lastPinAtMs + minGapMs - now).coerceAtLeast(0L)
            val waitMs = maxOf(waitFlood, waitGap)
            if (waitMs > 0L) delay(waitMs)
            lastPinAtMs = System.currentTimeMillis()
        } finally {
            pinPaceMutex.unlock()
        }
    }

    private suspend fun acquireUploadSlot() {
        while (true) {
            val now = System.currentTimeMillis()
            val waitFlood = (writeFloodUntilMs - now).coerceAtLeast(0L)
            if (waitFlood > 0L) {
                delay(waitFlood.coerceAtMost(5_000L))
                continue
            }
            var acquired = false
            uploadGateMutex.withLock {
                val cap = minOf(currentUploadCap, configuredUploadLimit).coerceAtLeast(1)
                if (activeUploads < cap) {
                    activeUploads++
                    acquired = true
                }
            }
            if (acquired) return
            delay(150L)
        }
    }

    private suspend fun releaseUploadSlot(hadFlood: Boolean) {
        uploadGateMutex.withLock {
            if (activeUploads > 0) activeUploads--
            if (!hadFlood) {
                val now = System.currentTimeMillis()
                val targetMax = configuredUploadLimit.coerceIn(1, DEFAULT_UPLOAD_CONCURRENCY)
                if (currentUploadCap < targetMax && now - lastUploadFloodAtMs > 25_000L) {
                    cleanUploadsSinceFlood++
                    if (cleanUploadsSinceFlood >= 3) {
                        cleanUploadsSinceFlood = 0
                        currentUploadCap = (currentUploadCap + 1).coerceAtMost(targetMax)
                    }
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun <R : TdApi.Object> sendRaw(f: TdApi.Function<R>): R =
        suspendCancellableCoroutine { cont ->
            client.send(f) { obj ->
                if (obj is TdApi.Error) cont.resumeWithException(TdException(obj.code, obj.message))
                else cont.resume(obj as R)
            }
        }

    private enum class RpcBucket { LOCAL, READ, WRITE, PIN }

    private fun bucketFor(f: TdApi.Function<*>): RpcBucket = when (f) {
        is TdApi.GetFile,
        is TdApi.CancelDownloadFile,
        is TdApi.OptimizeStorage,
        is TdApi.DeleteFile,
        is TdApi.GetChat,
        is TdApi.GetChats,
        is TdApi.SearchChats -> RpcBucket.LOCAL
        is TdApi.PinChatMessage -> RpcBucket.PIN
        is TdApi.SendMessage,
        is TdApi.ForwardMessages,
        is TdApi.EditMessageCaption,
        is TdApi.DeleteMessages,
        is TdApi.CreateNewSupergroupChat,
        is TdApi.SetChatTitle,
        is TdApi.DeleteChat -> RpcBucket.WRITE
        else -> RpcBucket.READ
    }

    suspend fun <R : TdApi.Object> send(f: TdApi.Function<R>): R {
        val bucket = bucketFor(f)
        if (bucket == RpcBucket.LOCAL) return sendRaw(f)

        var attempt = 0
        while (true) {
            val now = System.currentTimeMillis()
            val waitFlood = when (bucket) {
                RpcBucket.WRITE -> (writeFloodUntilMs - now).coerceAtLeast(0L)
                RpcBucket.PIN -> (pinFloodUntilMs - now).coerceAtLeast(0L)
                RpcBucket.READ -> (readFloodUntilMs - now).coerceAtLeast(0L)
                RpcBucket.LOCAL -> 0L
            }
            if (waitFlood > 0L && attempt == 0) delay(waitFlood.coerceAtMost(300_000L))
            try {
                return sendRaw(f)
            } catch (e: TdException) {
                if (!isFloodError(e.code, e.message) || attempt >= 4) throw e
                val sec = parseRetryAfterSec(e.message) ?: (2L shl attempt)
                when (bucket) {
                    RpcBucket.WRITE -> noteWriteFloodWait(sec)
                    RpcBucket.PIN -> notePinFloodWait(sec)
                    RpcBucket.READ -> noteReadFloodWait(sec)
                    RpcBucket.LOCAL -> Unit
                }
                val maxWait = if (bucket == RpcBucket.READ) 45L else 300L
                delay((sec + 1L).coerceIn(1L, maxWait) * 1000L)
                attempt++
            }
        }
    }

    private fun attachSendWaiter(oldMessageId: Long): CompletableDeferred<Long> {
        val d = CompletableDeferred<Long>()
        val early = earlySendResults.remove(oldMessageId)
        if (early != null) {
            early.fold(
                onSuccess = { d.complete(it) },
                onFailure = { d.completeExceptionally(it) },
            )
            return d
        }
        sendWaiters[oldMessageId] = d
        // Verifica novamente caso a atualização tenha chegado entre o remove e o put.
        val raceEarly = earlySendResults.remove(oldMessageId)
        if (raceEarly != null && sendWaiters.remove(oldMessageId, d)) {
            raceEarly.fold(
                onSuccess = { d.complete(it) },
                onFailure = { d.completeExceptionally(it) },
            )
        }
        return d
    }

    private suspend fun awaitPendingSend(
        oldMessageId: Long,
        stallTimeoutMs: Long,
        lastProgressAt: (() -> Long)? = null,
    ): Long {
        val waiter = attachSendWaiter(oldMessageId)
        try {
            var lastActive = System.currentTimeMillis()
            while (currentCoroutineContext().isActive) {
                val done = withTimeoutOrNull(2_000L) { waiter.await() }
                if (done != null) return done
                val now = System.currentTimeMillis()
                val pAt = lastProgressAt?.invoke() ?: 0L
                if (pAt > lastActive) lastActive = pAt
                if (now - lastActive >= stallTimeoutMs) {
                    throw IllegalStateException("Tempo esgotado aguardando confirmação do Telegram.")
                }
            }
            throw kotlinx.coroutines.CancellationException()
        } finally {
            sendWaiters.remove(oldMessageId, waiter)
        }
    }

    // ---------- Login ----------
    suspend fun sendPhone(phone: String) { send(TdApi.SetAuthenticationPhoneNumber(phone, null)) }
    suspend fun sendCode(code: String) { send(TdApi.CheckAuthenticationCode(code)) }
    suspend fun sendPassword(pw: String) { send(TdApi.CheckAuthenticationPassword(pw)) }
    suspend fun logout() {
        clearLocalIndexCache()
        send(TdApi.LogOut())
    }

    // ---------- Chats / índice ----------
    private suspend fun loadAllChats() {
        val lists = listOf<TdApi.ChatList>(TdApi.ChatListMain(), TdApi.ChatListArchive())
        for (list in lists) {
            var guard = 0
            while (guard++ < 80) {
                try {
                    send(TdApi.LoadChats(list, 100))
                    delay(20L)
                } catch (e: TdException) {
                    if (e.code == 404) break else throw e
                }
            }
        }
    }

    private suspend fun findChatByTitle(title: String): Long? {
        val target = title.trim().lowercase()
        val found = runCatching { send(TdApi.SearchChats(title, null, 20)) }.getOrNull()
        if (found != null) {
            for (id in found.chatIds) {
                val chat = runCatching { send(TdApi.GetChat(id)) }.getOrNull() ?: continue
                if (chat.title.trim().lowercase() == target) return id
            }
        }
        val lists = listOf<TdApi.ChatList>(TdApi.ChatListMain(), TdApi.ChatListArchive())
        for (list in lists) {
            val chats = runCatching { send(TdApi.GetChats(list, 500)) }.getOrNull() ?: continue
            for (id in chats.chatIds) {
                val chat = runCatching { send(TdApi.GetChat(id)) }.getOrNull() ?: continue
                if (chat.title.trim().lowercase() == target) return id
            }
        }
        return null
    }

    /**
     * Garante exclusivamente o canal principal "TeleDrive".
     * Não procura, não renomeia e não depende de canais ou estruturas antigas.
     */
    private suspend fun ensureMainChannel(): Long {
        mainChatId?.let { return it }
        return mainChannelMutex.withLock {
            mainChatId?.let { return@withLock it }
            findChatByTitle(MAIN_CHANNEL_TITLE)?.let { existing ->
                saveMainChatId(existing)
                return@withLock existing
            }
            loadAllChats()
            val existing = findChatByTitle(MAIN_CHANNEL_TITLE)
            if (existing != null) {
                saveMainChatId(existing)
                return@withLock existing
            }
            val created = createChannel(MAIN_CHANNEL_TITLE)
            saveMainChatId(created)
            created
        }
    }

    private fun isIndexMessage(m: TdApi.Message): Boolean {
        val c = m.content
        if (c !is TdApi.MessageDocument) return false
        val name = c.document.fileName.lowercase()
        return name.startsWith("teledrive-indice") && name.endsWith(".json")
    }

    private fun revOf(m: TdApi.Message): Long {
        val text = (m.content as? TdApi.MessageDocument)?.caption?.text ?: return 0
        return Regex("rev\\s+(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0
    }

    /**
     * Garante o canal "Xerife TeleDisco" e baixa o índice mais recente.
     * Só cria a revisão 1 automaticamente se a leitura do canal confirmar que ainda não há índice.
     */
    suspend fun fetchLatestIndexJson(): String {
        val chatId = ensureMainChannel()

        val cands = ArrayList<TdApi.Message>()
        var historyOk = false
        var lastReadError: Exception? = null
        try {
            val pinned = send(TdApi.GetChatPinnedMessage(chatId))
            if (isIndexMessage(pinned)) cands += pinned
        } catch (e: TdException) {
            if (e.code != 404) lastReadError = e
        }
        try {
            val history = send(TdApi.GetChatHistory(chatId, 0, 0, 50, false))
            historyOk = true
            cands += history.messages.filter { isIndexMessage(it) }
        } catch (e: TdException) {
            lastReadError = e
        }
        val msg = cands.maxWithOrNull(compareBy<TdApi.Message>({ revOf(it) }, { it.date }))
        if (msg != null) {
            if (msg.id == cachedIndexMsgId) {
                loadCachedIndexJson()?.let { return it }
            }
            val file = fileOf(msg)
            val done = download(file.id, priority = 32, timeoutMs = 45_000L)
            val path = done.local.path
            if (!done.local.isDownloadingCompleted || path.isNullOrEmpty()) {
                throw IllegalStateException("Falha ao baixar o índice.")
            }
            val text = File(path).readText(Charsets.UTF_8)
            saveIndexToDiskCache(msg.id, text)
            return text
        }

        if (!historyOk) {
            throw (lastReadError ?: IllegalStateException("Não foi possível ler o canal principal no Telegram."))
        }

        val initial = buildInitialIndexFromChannel(chatId)
        publishIndex(initial, 1L)
        return initial
    }

    data class IndexFetchResult(val json: String, val fromCache: Boolean)

    /**
     * Busca o índice para navegação: se o aparelho estiver offline ou falhar a conexão,
     * utiliza imediatamente o último índice salvo em disco.
     */
    suspend fun fetchIndexForBrowsing(): IndexFetchResult {
        val cached = loadCachedIndexJson()
        if (cached != null && isTdlibOffline()) {
            return IndexFetchResult(cached, fromCache = true)
        }
        return try {
            val live = fetchLatestIndexJson()
            IndexFetchResult(live, fromCache = false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (cached != null) IndexFetchResult(cached, fromCache = true) else throw e
        }
    }

    private data class MediaInfo(val fileName: String, val size: Long, val caption: String)

    private fun extractMediaInfo(m: TdApi.Message): MediaInfo? = when (val c = m.content) {
        is TdApi.MessageDocument -> MediaInfo(
            fileName = c.document.fileName.ifBlank { "arquivo_${m.id ushr 20}" },
            size = c.document.document.size.takeIf { it > 0 } ?: c.document.document.expectedSize,
            caption = c.caption?.text.orEmpty(),
        )
        is TdApi.MessageVideo -> MediaInfo(
            fileName = c.video.fileName.ifBlank { "video_${m.id ushr 20}.mp4" },
            size = c.video.video.size.takeIf { it > 0 } ?: c.video.video.expectedSize,
            caption = c.caption?.text.orEmpty(),
        )
        is TdApi.MessageAudio -> MediaInfo(
            fileName = c.audio.fileName.ifBlank { "audio_${m.id ushr 20}.mp3" },
            size = c.audio.audio.size.takeIf { it > 0 } ?: c.audio.audio.expectedSize,
            caption = c.caption?.text.orEmpty(),
        )
        is TdApi.MessageAnimation -> MediaInfo(
            fileName = c.animation.fileName.ifBlank { "anim_${m.id ushr 20}.mp4" },
            size = c.animation.animation.size.takeIf { it > 0 } ?: c.animation.animation.expectedSize,
            caption = c.caption?.text.orEmpty(),
        )
        is TdApi.MessagePhoto -> c.photo.sizes.maxByOrNull { it.photo.size }?.let {
            MediaInfo(
                fileName = "foto_${m.id ushr 20}.jpg",
                size = it.photo.size.takeIf { s -> s > 0 } ?: it.photo.expectedSize,
                caption = c.caption?.text.orEmpty(),
            )
        }
        else -> null
    }

    private suspend fun buildInitialIndexFromChannel(chatId: Long): String {
        val msgs = ArrayList<TdApi.Message>()
        var fromId = 0L
        var pages = 0
        while (pages++ < 10) {
            val hist = runCatching { send(TdApi.GetChatHistory(chatId, fromId, 0, 100, false)) }.getOrNull()
                ?: break
            val batch = hist.messages
            if (batch.isEmpty()) break
            msgs += batch
            val oldest = batch.last().id
            if (oldest == fromId) break
            fromId = oldest
        }
        if (msgs.isEmpty()) return IndexEditor.newIndex()

        val grouped = LinkedHashMap<String, MutableList<NewPart>>()
        for (m in msgs.asReversed()) {
            if (isIndexMessage(m)) continue
            val media = extractMediaInfo(m) ?: continue
            val rawCap = media.caption.trim()
            val firstLine = rawCap.lineSequence().firstOrNull()?.trim().orEmpty()
            val destPath = if (firstLine.startsWith("📁 ")) {
                val p = firstLine.removePrefix("📁 ").substringBefore(" (parte ").trim()
                if (p.startsWith("/")) p else "/$p"
            } else {
                "/" + media.fileName
            }
            grouped.getOrPut(destPath) { ArrayList() } += NewPart(m.id ushr 20, media.size, null)
        }
        val files = grouped.map { (path, parts) -> NewFile(path, parts.sumOf { it.size }, parts) }
        val base = IndexEditor.newIndex()
        val json = if (files.isEmpty()) base else IndexEditor.addFiles(base, files).json
        return JSONObject(json).put("rev", 1L).put("savedAt", System.currentTimeMillis()).toString()
    }

    // ---------- Arquivos ----------
    private fun fileOf(m: TdApi.Message): TdApi.File = when (val c = m.content) {
        is TdApi.MessageDocument -> c.document.document
        is TdApi.MessageVideo -> c.video.video
        is TdApi.MessageAudio -> c.audio.audio
        is TdApi.MessageAnimation -> c.animation.animation
        is TdApi.MessagePhoto -> c.photo.sizes.maxByOrNull { it.photo.size }?.photo
            ?: throw IllegalStateException("Foto sem arquivo.")
        else -> throw IllegalStateException("A mensagem não contém um arquivo.")
    }

    /** O id de mensagem do TDLib é o id do servidor deslocado 20 bits. */
    suspend fun partFile(chatId: Long, serverMsgId: Long): TdApi.File {
        val m = send(TdApi.GetMessage(chatId, serverMsgId shl 20))
        return fileOf(m)
    }

    data class MessageMeta(
        val uploadDateMs: Long,
        val width: Int,
        val height: Int,
        val durationSec: Int,
        val mimeType: String?,
        val localCompletedPath: String?,
        val fileId: Int,
    )

    suspend fun getMessageMeta(chatId: Long, serverMsgId: Long): MessageMeta? = runCatching {
        val m = send(TdApi.GetMessage(chatId, serverMsgId shl 20))
        val dateMs = m.date.toLong() * 1000L
        when (val c = m.content) {
            is TdApi.MessageDocument -> {
                val f = c.document.document
                val completed = f.local.path?.takeIf { f.local.isDownloadingCompleted && it.isNotEmpty() }
                MessageMeta(dateMs, 0, 0, 0, c.document.mimeType, completed, f.id)
            }
            is TdApi.MessageVideo -> {
                val f = c.video.video
                val completed = f.local.path?.takeIf { f.local.isDownloadingCompleted && it.isNotEmpty() }
                MessageMeta(dateMs, c.video.width, c.video.height, c.video.duration, c.video.mimeType, completed, f.id)
            }
            is TdApi.MessageAnimation -> {
                val f = c.animation.animation
                val completed = f.local.path?.takeIf { f.local.isDownloadingCompleted && it.isNotEmpty() }
                MessageMeta(dateMs, c.animation.width, c.animation.height, c.animation.duration, c.animation.mimeType, completed, f.id)
            }
            is TdApi.MessagePhoto -> {
                val best = c.photo.sizes.maxByOrNull { it.photo.size }
                val f = best?.photo
                val completed = f?.local?.path?.takeIf { f.local.isDownloadingCompleted && it.isNotEmpty() }
                MessageMeta(dateMs, best?.width ?: 0, best?.height ?: 0, 0, "image/jpeg", completed, f?.id ?: 0)
            }
            else -> MessageMeta(dateMs, 0, 0, 0, null, null, 0)
        }
    }.getOrNull()

    suspend fun download(fileId: Int, priority: Int = 20, timeoutMs: Long = 0L): TdApi.File {
        if (timeoutMs <= 0L) return send(TdApi.DownloadFile(fileId, priority, 0, 0, true))
        val done = withTimeoutOrNull(timeoutMs) {
            send(TdApi.DownloadFile(fileId, priority, 0, 0, true))
        }
        if (done != null) return done
        cancelDownload(fileId)
        throw IOException("Tempo esgotado ao baixar arquivo do Telegram.")
    }

    suspend fun deleteFile(fileId: Int) { runCatching { sendRaw(TdApi.DeleteFile(fileId)) } }

    // ---------- Escrita ----------
    /** Envia um novo teledrive-indice.json ao canal principal e o fixa. */
    suspend fun publishIndex(json: String, rev: Long): Long {
        val chatId = mainChatId ?: throw IllegalStateException("Canal principal desconhecido.")
        val dir = File(ctx.cacheDir, "idx-$rev-${System.nanoTime()}").also { it.mkdirs() }
        val f = File(dir, "teledrive-indice.json").also { it.writeText(json, Charsets.UTF_8) }

        try {
            var newId: Long? = null
            var attempt = 0
            while (newId == null) {
                paceWriteRequest(1_200L)
                val doc = TdApi.InputMessageDocument()
                doc.document = TdApi.InputDocument(TdApi.InputFileLocal(f.absolutePath), null, true)
                doc.caption = TdApi.FormattedText("#teledrive-v1 índice rev $rev", emptyArray<TdApi.TextEntity>())
                val req = TdApi.SendMessage()
                req.chatId = chatId
                req.options = TdApi.MessageSendOptions().apply { disableNotification = true }
                req.inputMessageContent = doc
                val pending = send(req)
                try {
                    newId = awaitPendingSend(pending.id, stallTimeoutMs = 150_000L)
                } catch (e: TdException) {
                    if (isFloodError(e.code, e.message) && attempt < 4) {
                        val sec = parseRetryAfterSec(e.message) ?: (3L shl attempt)
                        noteWriteFloodWait(sec)
                        delay((sec + 1L).coerceIn(1L, 300L) * 1000L)
                        attempt++
                    } else {
                        throw e
                    }
                }
            }

            val finalId = newId
            markOwnPublishedMsg(finalId)
            saveIndexToDiskCache(finalId, json)
            pinIndexMessageResilient(chatId, finalId)
            return finalId
        } finally {
            runCatching { dir.deleteRecursively() }
        }
    }

    private suspend fun pinIndexMessageResilient(chatId: Long, messageId: Long) {
        val now = System.currentTimeMillis()
        val waitRemaining = (pinFloodUntilMs - now).coerceAtLeast(0L)
        if (waitRemaining > 25_000L) {
            scheduleDeferredPin(chatId, messageId, waitRemaining + 1_000L)
            return
        }
        try {
            pacePinRequest(2_000L)
            val pin = TdApi.PinChatMessage().apply {
                this.chatId = chatId
                this.messageId = messageId
                this.disableNotification = true
                this.onlyForSelf = false
            }
            sendRaw(pin)
        } catch (e: TdException) {
            if (isFloodError(e.code, e.message)) {
                val sec = parseRetryAfterSec(e.message) ?: 20L
                notePinFloodWait(sec)
                scheduleDeferredPin(chatId, messageId, (sec + 1L).coerceIn(2L, 300L) * 1000L)
            } else if (e.code != 400) {
                throw e
            }
        }
    }

    private fun scheduleDeferredPin(chatId: Long, messageId: Long, delayMs: Long) {
        scope.launch {
            delay(delayMs.coerceAtMost(305_000L))
            if (cachedIndexMsgId != messageId) return@launch
            runCatching {
                pacePinRequest(2_000L)
                sendRaw(
                    TdApi.PinChatMessage().apply {
                        this.chatId = chatId
                        this.messageId = messageId
                        this.disableNotification = true
                        this.onlyForSelf = false
                    },
                )
            }
        }
    }

    /**
     * Publica alterações de lote no índice protegendo contra sobrescrita simultânea por outro dispositivo.
     * Deve ser chamado dentro de [indexMutex].
     */
    suspend fun publishMergedBatch(
        expectedServerMsgIds: Set<Long>,
        applyOnJson: (latestJson: String) -> IndexEditor.Result,
    ) {
        var latest = fetchLatestIndexJson()
        var currentRes = applyOnJson(latest)
        var sentId = publishIndex(currentRes.json, currentRes.newRev)
        if (expectedServerMsgIds.isEmpty()) return

        val chatId = mainChatId ?: return
        repeat(2) { mergeAttempt ->
            delay(650L + Random.nextLong(200L, 700L) * (mergeAttempt + 1))
            val hist = runCatching { send(TdApi.GetChatHistory(chatId, 0, 0, 10, false)) }.getOrNull() ?: return
            val competing = hist.messages
                .filter { isIndexMessage(it) && it.id != sentId && it.id !in ownPublishedMsgIds }
                .maxWithOrNull(compareBy<TdApi.Message>({ revOf(it) }, { it.date }))
                ?: return
            val competingRev = revOf(competing)
            if (competingRev < currentRes.newRev && competing.date < (System.currentTimeMillis() / 1000L - 10L)) {
                return
            }
            val competingFile = fileOf(competing)
            val downloaded = runCatching { download(competingFile.id, priority = 32, timeoutMs = 30_000L) }.getOrNull() ?: return
            val competingPath = downloaded.local.path ?: return
            if (!downloaded.local.isDownloadingCompleted) return
            val competingJson = File(competingPath).readText(Charsets.UTF_8)
            val parsedCompeting = runCatching { IndexParser.parse(competingJson) }.getOrNull() ?: return
            val presentIds = parsedCompeting.nodes.values.asSequence()
                .flatMap { it.parts.asSequence() }
                .map { it.msgId }
                .toSet()
            if (expectedServerMsgIds.all { it in presentIds }) {
                saveIndexToDiskCache(competing.id, competingJson)
                return
            }
            val merged = applyOnJson(competingJson)
            val targetRev = maxOf(parsedCompeting.rev, currentRes.newRev) + 1L
            val normalizedJson = JSONObject(merged.json).put("rev", targetRev).toString()
            currentRes = IndexEditor.Result(normalizedJson, targetRev, merged.moved)
            sentId = publishIndex(currentRes.json, currentRes.newRev)
        }
    }

    suspend fun deleteMessages(chatId: Long, serverIds: List<Long>) {
        for (chunk in serverIds.chunked(100)) {
            paceWriteRequest(400L)
            send(TdApi.DeleteMessages(chatId, chunk.map { it shl 20 }.toLongArray(), true))
        }
    }

    /** Copia mensagens no servidor do Telegram (sem baixar nem reenviar) e devolve os novos serverMsgIds na mesma ordem. */
    suspend fun copyMessages(fromChatId: Long, toChatId: Long, serverIds: List<Long>): List<Long> {
        if (serverIds.isEmpty()) return emptyList()
        val out = ArrayList<Long>(serverIds.size)
        for (chunk in serverIds.chunked(50)) {
            var attempt = 0
            while (true) {
                paceWriteRequest(1_000L)
                val req = TdApi.ForwardMessages(
                    toChatId,
                    null,
                    fromChatId,
                    chunk.map { it shl 20 }.toLongArray(),
                    TdApi.MessageSendOptions().apply { disableNotification = true },
                    true,
                    false,
                )
                val res = send(req)
                val pendingIds = res.messages.map { it.id }
                if (pendingIds.size != chunk.size) {
                    throw IllegalStateException("Telegram não retornou todas as cópias esperadas.")
                }
                var floodSec: Long? = null
                val finalIds = ArrayList<Long>(pendingIds.size)
                for (pid in pendingIds) {
                    try {
                        finalIds += awaitPendingSend(pid, stallTimeoutMs = 150_000L)
                    } catch (e: TdException) {
                        if (isFloodError(e.code, e.message) && attempt < 4) {
                            floodSec = parseRetryAfterSec(e.message) ?: (3L shl attempt)
                            break
                        }
                        throw e
                    }
                }
                if (floodSec != null) {
                    val sec = floodSec
                    noteWriteFloodWait(sec)
                    delay((sec + 1L).coerceIn(1L, 300L) * 1000L)
                    attempt++
                    continue
                }
                for (finalId in finalIds) {
                    out += (finalId ushr 20)
                }
                break
            }
            if (serverIds.size > 50) delay(500)
        }
        return out
    }

    suspend fun editCaption(chatId: Long, serverMsgId: Long, text: String) {
        paceWriteRequest(600L)
        val r = TdApi.EditMessageCaption()
        r.chatId = chatId
        r.messageId = serverMsgId shl 20
        r.caption = TdApi.FormattedText(text, emptyArray<TdApi.TextEntity>())
        send(r)
    }

    class ThumbResult(val path: String?, val miniBytes: ByteArray?)

    /** Caminho local da miniatura (gerada pelo Telegram) e minithumbnail embutida, se houver. */
    suspend fun thumbnailData(chatId: Long, serverMsgId: Long): ThumbResult {
        val m = send(TdApi.GetMessage(chatId, serverMsgId shl 20))
        val mini: ByteArray? = when (val c = m.content) {
            is TdApi.MessageDocument -> c.document.minithumbnail?.data
            is TdApi.MessageVideo -> c.video.minithumbnail?.data
            is TdApi.MessageAnimation -> c.animation.minithumbnail?.data
            is TdApi.MessagePhoto -> c.photo.minithumbnail?.data
            else -> null
        }
        val thumb: TdApi.File? = when (val c = m.content) {
            is TdApi.MessageDocument -> c.document.thumbnail?.file
            is TdApi.MessageVideo -> c.video.thumbnail?.file
            is TdApi.MessageAnimation -> c.animation.thumbnail?.file
            is TdApi.MessagePhoto -> c.photo.sizes.minByOrNull { it.width }?.photo
            else -> null
        }
        if (thumb == null) return ThumbResult(null, mini)
        val f = download(thumb.id, priority = 4, timeoutMs = 20_000L)
        val path = f.local.path
        val okPath = if (f.local.isDownloadingCompleted && !path.isNullOrEmpty()) path else null
        return ThumbResult(okPath, mini)
    }

    /** Caminho local da miniatura (gerada pelo Telegram) da mensagem, ou null se não houver. */
    suspend fun thumbnailPath(chatId: Long, serverMsgId: Long): String? = thumbnailData(chatId, serverMsgId).path

    // ---------- Canais ----------
    /** Cria um canal privado e devolve o chat id. */
    suspend fun createChannel(title: String): Long {
        paceWriteRequest(1_500L)
        return send(TdApi.CreateNewSupergroupChat(title, false, true, "TeleDrive", null, 0, false)).id
    }

    /** Cria o canal "TeleDrive" e o índice inicial (conta nova). */
    suspend fun bootstrapMainChannel() {
        mainChatId = createChannel(MAIN_CHANNEL_TITLE)
        publishIndex(IndexEditor.newIndex(), 1)
    }

    suspend fun setChatTitle(chatId: Long, title: String) {
        paceWriteRequest(800L)
        send(TdApi.SetChatTitle(chatId, title))
    }

    suspend fun deleteChat(chatId: Long) {
        paceWriteRequest(800L)
        send(TdApi.DeleteChat(chatId))
    }

    // ---------- Envio de arquivos ----------
    /** Lista mensagens recentes de um canal para reconciliação pós-queda. */
    suspend fun fetchRecentChannelMessages(chatId: Long, limit: Int = 150): List<ChannelMessageRecord> {
        val out = ArrayList<ChannelMessageRecord>()
        var fromId = 0L
        while (out.size < limit) {
            val batchSize = minOf(100, limit - out.size)
            val hist = runCatching { send(TdApi.GetChatHistory(chatId, fromId, 0, batchSize, false)) }.getOrNull()
                ?: break
            val msgs = hist.messages
            if (msgs.isEmpty()) break
            for (m in msgs) {
                if (isIndexMessage(m)) continue
                val media = extractMediaInfo(m) ?: continue
                val f = runCatching { fileOf(m) }.getOrNull()
                val rid = f?.remote?.uniqueId?.takeIf { it.isNotBlank() } ?: f?.remote?.id
                out += ChannelMessageRecord(
                    serverMsgId = m.id ushr 20,
                    remoteFileId = rid,
                    fileName = media.fileName,
                    size = media.size,
                    caption = media.caption,
                    dateMs = m.date * 1000L,
                )
            }
            val oldest = msgs.last().id
            if (oldest == fromId) break
            fromId = oldest
        }
        return out
    }

    /** Envia um arquivo local como documento e devolve serverMsgId, tamanho e remoteUniqueId. */
    suspend fun sendDocumentDetailed(
        chatId: Long,
        file: File,
        caption: String,
        thumbFile: File? = null,
        thumbWidth: Int = 0,
        thumbHeight: Int = 0,
        onProgress: (Long) -> Unit,
    ): UploadedPartInfo {
        var hadFlood = false
        acquireUploadSlot()
        var progress: Job? = null
        try {
            var attempt = 0
            while (true) {
                paceWriteRequest(850L)
                val doc = TdApi.InputMessageDocument()
                val inputThumb = if (thumbFile != null && thumbFile.exists()) {
                    TdApi.InputThumbnail(TdApi.InputFileLocal(thumbFile.absolutePath), thumbWidth, thumbHeight)
                } else null
                doc.document = TdApi.InputDocument(TdApi.InputFileLocal(file.absolutePath), inputThumb, true)
                doc.caption = TdApi.FormattedText(caption, emptyArray<TdApi.TextEntity>())
                val req = TdApi.SendMessage()
                req.chatId = chatId
                req.options = TdApi.MessageSendOptions().apply { disableNotification = true }
                req.inputMessageContent = doc
                val pending = send(req)

                progress?.cancel()
                val fid = (pending.content as? TdApi.MessageDocument)?.document?.document?.id
                val lastUploadedBytes = AtomicLong(-1L)
                val lastProgressAt = AtomicLong(System.currentTimeMillis())
                if (fid != null) {
                    progress = scope.launch {
                        fileUpdates.collect { f ->
                            if (f.id == fid) {
                                val up = f.remote.uploadedSize
                                if (up != lastUploadedBytes.get()) {
                                    lastUploadedBytes.set(up)
                                    lastProgressAt.set(System.currentTimeMillis())
                                }
                                onProgress(up)
                            }
                        }
                    }
                }
                try {
                    val msgId = awaitPendingSend(
                        oldMessageId = pending.id,
                        stallTimeoutMs = 150_000L,
                        lastProgressAt = { lastProgressAt.get() },
                    )
                    val finalMsg = runCatching { send(TdApi.GetMessage(chatId, msgId)) }.getOrNull()
                    val remoteFile = finalMsg?.let { runCatching { fileOf(it) }.getOrNull() }
                    val remoteId = remoteFile?.remote?.uniqueId?.takeIf { it.isNotBlank() } ?: remoteFile?.remote?.id
                    return UploadedPartInfo(msgId ushr 20, file.length(), remoteId)
                } catch (e: TdException) {
                    if (isFloodError(e.code, e.message) && attempt < 4) {
                        hadFlood = true
                        val sec = parseRetryAfterSec(e.message) ?: (3L shl attempt)
                        noteWriteFloodWait(sec)
                        delay((sec + 1L).coerceIn(1L, 300L) * 1000L)
                        attempt++
                    } else {
                        throw e
                    }
                }
            }
        } finally {
            progress?.cancel()
            withContext(NonCancellable) {
                releaseUploadSlot(hadFlood)
            }
        }
    }

    /** Envia um arquivo local como documento e devolve o id da mensagem no servidor. */
    suspend fun sendDocument(
        chatId: Long,
        file: File,
        caption: String,
        thumbFile: File? = null,
        thumbWidth: Int = 0,
        thumbHeight: Int = 0,
        onProgress: (Long) -> Unit,
    ): Long = sendDocumentDetailed(chatId, file, caption, thumbFile, thumbWidth, thumbHeight, onProgress).serverMsgId

    // ---------- Streaming / cache ----------
    suspend fun getFile(id: Int): TdApi.File = sendRaw(TdApi.GetFile(id))
    suspend fun startDownloadAt(id: Int, offset: Long, priority: Int = 24) {
        send(TdApi.DownloadFile(id, priority, offset, 0, false))
    }
    suspend fun cancelDownload(id: Int) {
        runCatching { sendRaw(TdApi.CancelDownloadFile(id, false)) }
    }

    /** Apaga os arquivos temporários que o TDLib guardou (miniaturas, vídeos vistos, etc.). */
    suspend fun clearCache() {
        val r = TdApi.OptimizeStorage()
        r.size = 0
        r.ttl = 0
        r.count = 0
        r.immunityDelay = 0
        r.chatLimit = 0
        sendRaw(r)
    }

    data class TelegramChatTarget(val chatId: Long, val title: String, val kindLabel: String)

    suspend fun listShareableChats(limit: Int = 50): List<TelegramChatTarget> {
        runCatching { send(TdApi.LoadChats(TdApi.ChatListMain(), limit)) }
        val chats = runCatching { send(TdApi.GetChats(TdApi.ChatListMain(), limit)) }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<TelegramChatTarget>()
        for (id in chats.chatIds) {
            val chat = runCatching { send(TdApi.GetChat(id)) }.getOrNull() ?: continue
            val kind = when (chat.type) {
                is TdApi.ChatTypePrivate -> "Conversa privada"
                is TdApi.ChatTypeBasicGroup -> "Grupo"
                is TdApi.ChatTypeSupergroup -> if ((chat.type as TdApi.ChatTypeSupergroup).isChannel) "Canal" else "Supergrupo"
                else -> "Chat"
            }
            if (chat.title.isNotBlank()) out += TelegramChatTarget(chat.id, chat.title, kind)
        }
        return out
    }

    /** Verifica se mensagens de uma amostra do índice ainda existem remotamente no Telegram. */
    suspend fun checkMessagesAvailable(targets: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
        val missing = ArrayList<Pair<Long, Long>>()
        for ((chatId, serverMsgId) in targets) {
            try {
                send(TdApi.GetMessage(chatId, serverMsgId shl 20))
            } catch (e: TdException) {
                if (e.code == 404 || e.message?.contains("not found", ignoreCase = true) == true) {
                    missing += (chatId to serverMsgId)
                }
            }
            delay(40L)
        }
        return missing
    }

    fun localCacheBytes(): Long {
        fun dirSize(f: File?): Long {
            if (f == null || !f.exists()) return 0L
            if (f.isFile) return f.length()
            return f.listFiles()?.sumOf { dirSize(it) } ?: 0L
        }
        val tdFilesDir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "td-files")
        return dirSize(ctx.cacheDir) + dirSize(tdFilesDir)
    }

    companion object {
        const val MAIN_CHANNEL_TITLE = "TeleDrive"
        const val DEFAULT_UPLOAD_CONCURRENCY = 7

        /** chat id do TDLib -> id do canal usado no índice. */
        fun channelIdOfChat(chatId: Long): Long = -1_000_000_000_000L - chatId

        /** id do índice (supergroup/canal) -> chat id do TDLib. */
        fun chatIdOfChannel(channelId: Long): Long = -1_000_000_000_000L - channelId

        fun parseFloodWaitSeconds(msg: String?): Long? {
            if (msg.isNullOrBlank()) return null
            return Regex("(?:(?:retry\\s+)?after\\s+|FLOOD_WAIT[_\\s]+)(\\d+)", RegexOption.IGNORE_CASE)
                .find(msg)?.groupValues?.get(1)?.toLongOrNull()
        }

        fun buildTelegramLink(chatId: Long, serverMsgId: Long): String {
            val ch = kotlin.math.abs(channelIdOfChat(chatId))
            return "https://t.me/c/$ch/$serverMsgId"
        }
    }
}
