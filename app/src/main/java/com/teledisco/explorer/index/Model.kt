package com.teledisco.explorer.index

/** Uma parte de um arquivo no Telegram. channelId == null => canal principal "TeleDrive". */
data class Part(val msgId: Long, val size: Long, val channelId: Long?)

data class Node(
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val mtime: Long,
    val parts: List<Part>,
    val ctime: Long = 0L,
) {
    val name: String get() = path.substringAfterLast('/')
}

class TeleIndex(
    val rev: Long,
    val nodes: Map<String, Node>,
    val children: Map<String, List<Node>>,
    /** caminho da pasta raiz em minúsculas ("/steamlibrary") -> id do canal. */
    val channels: Map<String, Long> = emptyMap(),
) {
    /** Canal de uma pasta/arquivo; null = canal principal "TeleDrive". */
    fun channelFor(path: String): Long? =
        if (path == "/" || path.isEmpty()) null else channels[rootOf(path).lowercase()]
}

fun rootOf(path: String): String = "/" + path.trim('/').substringBefore('/')

fun parentOf(path: String): String {
    val i = path.lastIndexOf('/')
    return if (i <= 0) "/" else path.substring(0, i)
}

private val IMG_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic")
private val VID_EXT = setOf("mp4", "mkv", "avi", "mov", "webm", "3gp")
private val AUD_EXT = setOf("mp3", "m4a", "ogg", "opus", "wav", "flac", "aac")
private val DOC_EXT = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "json", "md", "xml", "log", "rtf")

fun Node.ext(): String = name.substringAfterLast('.', "").lowercase()
fun Node.isImage(): Boolean = !isDir && ext() in IMG_EXT
fun Node.isVideo(): Boolean = !isDir && ext() in VID_EXT
fun Node.isAudio(): Boolean = !isDir && ext() in AUD_EXT
fun Node.isDocument(): Boolean = !isDir && ext() in DOC_EXT
fun Node.isMedia(): Boolean = isImage() || isVideo()
fun Node.isPlayableMedia(): Boolean = isImage() || isVideo() || isAudio()

data class Album(val key: String, val title: String, val items: List<Node>)
