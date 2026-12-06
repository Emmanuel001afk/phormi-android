package com.uong.phormi

import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.UnknownHostException
import java.nio.channels.ClosedChannelException
import java.util.Locale

/**
 * Which I/O failures are worth waiting out, and which are not.
 *
 * The transfer loop treats an [IOException] as a dropped connection and waits for the
 * network to come back. That is right for a timeout, a reset socket or an unfinished body,
 * and wrong for a full disk: those retries cannot succeed, they keep a foreground service
 * and its notification alive for a transfer that is already over, and the row reads
 * "Waiting for connection…" when the real problem is storage.
 *
 * Nothing classified here is a dead end. A failed download keeps its partial file and its
 * Retry button, so the user can start it again once they have freed space or fixed the
 * folder - the difference is that the browser stops pretending it is still trying.
 *
 * Storage wins over everything, then a recognisably network-shaped failure wins over the
 * permission rules: `SocketException: EACCES` is a refused connection, not an unwritable
 * Downloads folder, and only the second one is permanent.
 */
object PhormiDownloadFailurePolicy {
    /** A failure that retrying cannot fix, with the reason in the user's words. */
    data class Permanent(val reason: String)

    /** How far a cause chain is followed before it is treated as bottomed out. */
    const val MAX_CAUSE_DEPTH = 8

    const val NO_SPACE = "Not enough storage space to finish this download"
    const val CANNOT_WRITE = "Phormi cannot write to the Downloads folder"
    const val CANNOT_CREATE = "Phormi could not create the file in Downloads"
    const val REDIRECT_LOOP = "The site redirected this download too many times"
    const val UNREADABLE_RESPONSE = "The server sent a response Phormi could not read"

    private val SPACE_WORDS = listOf(
        "enospc", "no space left", "not enough space", "insufficient storage",
        "edquot", "disk quota", "quota exceeded", "storage full"
    )
    private val PERMISSION_WORDS = listOf(
        "erofs", "read-only file system", "readonly file system", "eacces", "permission denied"
    )
    private val PROTOCOL_TYPES = listOf("java.net.ProtocolException", "MalformedChunkCodingException")

    /**
     * Classify an I/O failure by walking its cause chain: a full disk usually reaches the
     * loop as a plain [IOException] whose message - or whose cause's message - carries the
     * errno.
     *
     * @return the permanent reason, or null when the transfer should keep waiting
     */
    fun classify(failure: Throwable): Permanent? {
        val chain = chainOf(failure)
        val words = chain.joinToString(" ") { "${it.javaClass.name} ${it.message.orEmpty()}" }
            .lowercase(Locale.US)
        return when {
            containsAny(words, SPACE_WORDS) -> Permanent(NO_SPACE)
            chain.any(::isNetworkShaped) -> null
            containsAny(words, PERMISSION_WORDS) -> Permanent(CANNOT_WRITE)
            // The engine's own words for a destination it could not produce or open.
            "could not create the downloads file" in words -> Permanent(CANNOT_CREATE)
            "could not open download" in words || "invalid download path" in words ->
                Permanent(CANNOT_WRITE)
            "too many download redirects" in words -> Permanent(REDIRECT_LOOP)
            chain.any { it is FileNotFoundException } -> Permanent(CANNOT_WRITE)
            matchesAnyType(chain.map { it.javaClass.name }, PROTOCOL_TYPES) ->
                Permanent(UNREADABLE_RESPONSE)
            else -> null
        }
    }

    /**
     * The failure and its causes, outermost first, capped so a pathological chain cannot
     * keep the transfer loop walking forever.
     */
    fun chainOf(failure: Throwable): List<Throwable> {
        val out = mutableListOf<Throwable>()
        var current: Throwable? = failure
        while (current != null && out.size < MAX_CAUSE_DEPTH) {
            out += current
            val next = current.cause
            if (next === current || out.any { it === next }) break
            current = next
        }
        return out
    }

    /** A failure whose shape says the network, not the storage, is at fault. */
    private fun isNetworkShaped(failure: Throwable): Boolean =
        failure is UnknownHostException ||
            failure is ConnectException ||
            failure is SocketException ||
            failure is InterruptedIOException ||
            failure is EOFException ||
            failure is ClosedChannelException ||
            failure is javax.net.ssl.SSLException

    private fun containsAny(haystack: String, needles: List<String>): Boolean =
        needles.any { it in haystack }

    /** A fully-qualified type matches a rule when it is that class or ends in that name. */
    private fun matchesAnyType(types: List<String>, rules: List<String>): Boolean =
        types.any { type -> rules.any { type == it || type.endsWith(".$it") } }
}
