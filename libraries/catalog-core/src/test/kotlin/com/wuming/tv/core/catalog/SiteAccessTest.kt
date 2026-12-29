package com.wuming.tv.core.catalog

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeoutException
import org.junit.Assert.*
import org.junit.Test

class SiteAccessTest {
    private val store = mutableMapOf<String, String>()
    private val key = SiteAccessKey("catalog", "one", "private url")
    private fun reopen() = SiteAccessHistory(store::get) { slot, value ->
        if (value == null) store.remove(slot) else store[slot] = value
    }

    @Test fun emptyRequiresAValidHomeWithoutCardsOrCategories() {
        assertEquals(SiteAccess.NORMAL, SiteAccess.home(true, false))
        assertEquals(SiteAccess.NORMAL, SiteAccess.home(false, true))
        assertEquals(SiteAccess.EMPTY, SiteAccess.home(false, false))
        assertEquals(SiteAccess.FAILED, SiteAccess.home(false, false, failed = true))
    }

    @Test fun nestedErrorsAndIpcMessagesRemainDistinguishable() {
        assertEquals(SiteAccess.MISSING, SiteAccess.failure(RuntimeException(IOException("HTTP 404"))))
        assertEquals(SiteAccess.MISSING, SiteAccess.failure(Exception("Provider error: HTTP 404")))
        assertEquals(SiteAccess.FAILED, SiteAccess.failure(IOException("HTTP 4040")))
        assertEquals(SiteAccess.FAILED, SiteAccess.failure(IOException("HTTP 502")))
        assertEquals(SiteAccess.TIMEOUT, SiteAccess.failure(TimeoutException()))
        assertEquals(SiteAccess.TIMEOUT, SiteAccess.failure(RuntimeException(SocketTimeoutException())))
        assertEquals(SiteAccess.TIMEOUT, SiteAccess.failure(IOException("connect timed out")))
        assertNull(SiteAccess.failure(CancellationException()))
        assertNull(SiteAccess.failure(RuntimeException(InterruptedException())))
    }

    @Test fun persistsOnlyOpaqueIdentifiersAndClearsOnSuccess() {
        val first = reopen()
        first.finish(first.begin(key), SiteAccess.EMPTY)
        assertFalse(store.toString().contains("private"))
        val next = reopen()
        assertEquals(SiteAccess.EMPTY, next.status(key))
        assertEquals(SiteAccess.NORMAL, next.status(SiteAccessKey("catalog", "one", "new url")))
        assertEquals(SiteAccess.NORMAL, next.status(SiteAccessKey("other", "one", "private url")))
        assertEquals(SiteAccess.NORMAL, next.status(SiteAccessKey("catalog", "two", "private url")))
        next.finish(next.begin(key), SiteAccess.NORMAL)
        assertTrue(store.isEmpty())
        assertEquals(SiteAccess.NORMAL, reopen().status(key))
    }

    @Test fun lateOrCancelledAttemptsCannotOverrideTheLastOutcome() {
        val history = reopen()
        val old = history.begin(key)
        val current = history.begin(key)
        assertTrue(history.finish(current, SiteAccess.MISSING))
        assertFalse(history.finish(old, SiteAccess.NORMAL))
        assertFalse(history.finish(current, SiteAccess.EMPTY))
        assertFalse(history.finish(history.begin(key), null))
        assertEquals(SiteAccess.MISSING, history.status(key))
    }
}
