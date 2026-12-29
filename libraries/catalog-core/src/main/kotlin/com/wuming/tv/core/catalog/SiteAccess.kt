package com.wuming.tv.core.catalog

import com.wuming.tv.core.base.Digests
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeoutException

/** Outcome of the last completed home request. Search, artwork and playback are independent. */
enum class SiteAccess {
    NORMAL, EMPTY, MISSING, TIMEOUT, FAILED;

    companion object {
        fun home(hasItems: Boolean, hasCategories: Boolean, failed: Boolean = false): SiteAccess = when {
            hasItems || hasCategories -> NORMAL
            failed -> FAILED
            else -> EMPTY
        }

        private val missing = Regex("""\bHTTP(?:/\d(?:\.\d)?)?\s+404\b""", RegexOption.IGNORE_CASE)
        private val timeout = Regex("""\b(?:timeout|timed out)\b""", RegexOption.IGNORE_CASE)

        /** Provider IPC can retain only a message. Never persist or display that message. */
        @JvmStatic fun failure(error: Throwable): SiteAccess? {
            val causes = generateSequence(error) { it.cause }.take(12).toList()
            if (causes.any { it is CancellationException || it is InterruptedException }) return null
            if (causes.any { it is TimeoutException || it is SocketTimeoutException }) return TIMEOUT
            for (cause in causes) {
                val message = cause.message?.take(256) ?: continue
                if (missing.containsMatchIn(message)) return MISSING
                if (timeout.containsMatchIn(message)) return TIMEOUT
            }
            return FAILED
        }
    }
}

/** A different provider definition must not inherit an earlier failure at the same site key. */
class SiteAccessKey(catalog: String, key: String, vararg definition: String) {
    internal val slot = digest(arrayOf(catalog, key))
    internal val fingerprint = digest(definition)

    private fun digest(parts: Array<out String>) = Digests.sha256Hex(buildString {
        for (part in parts) append(part.length).append(':').append(part)
    })
}

class SiteAccessHistory(
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
) {
    class Attempt internal constructor(internal val key: SiteAccessKey)

    private val active = mutableMapOf<String, Attempt>()

    @Synchronized fun begin(key: SiteAccessKey): Attempt =
        Attempt(key).also { active[key.slot] = it }

    @Synchronized fun finish(attempt: Attempt, outcome: SiteAccess?): Boolean {
        val key = attempt.key
        if (!active.remove(key.slot, attempt) || outcome == null) return false
        val record = if (outcome == SiteAccess.NORMAL) null else key.fingerprint + outcome.name
        if (read(key.slot) != record) write(key.slot, record)
        return true
    }

    @Synchronized fun status(key: SiteAccessKey): SiteAccess {
        val record = read(key.slot) ?: return SiteAccess.NORMAL
        return SiteAccess.entries.firstOrNull { record == key.fingerprint + it.name } ?: SiteAccess.NORMAL
    }
}
