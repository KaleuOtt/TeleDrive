package com.teledisco.explorer.backup

import java.io.InputStream
import java.security.MessageDigest

object HashUtil {
    private const val BUF_SIZE = 256 * 1024

    fun sha256(stream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUF_SIZE)
        stream.use { ins ->
            while (true) {
                val read = ins.read(buf)
                if (read < 0) break
                if (read > 0) digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Bytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
