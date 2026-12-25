package com.wuming.android.tv.api.provider;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.wuming.tv.core.source.ProviderHealthPolicy;

import org.junit.Test;

import java.lang.reflect.Field;
import java.util.concurrent.ThreadPoolExecutor;

public class ProviderClientExecutorTest {

    @Test
    public void repeatedEmptyDetailsKeepAiDramaAvailable() {
        ProviderHealthPolicy health = new ProviderHealthPolicy();
        ProviderException emptyTitle = new ProviderException("Provider error: 分集为空");
        long now = 1_000L;

        for (int attempt = 0; attempt < 5; attempt++) {
            ProviderClient.recordResponseFailure(health, "AiDj", ProviderProtocol.DETAIL, emptyTitle, now);
        }

        assertEquals(0, health.retryAfter("AiDj", now));
    }

    @Test
    public void emptyDetailDoesNotClearEarlierProviderFailures() {
        ProviderHealthPolicy health = new ProviderHealthPolicy();
        ProviderException transportError = new ProviderException("Provider process terminated during request");
        ProviderException emptyTitle = new ProviderException("Provider error: 分集为空");
        long now = 1_000L;

        ProviderClient.recordResponseFailure(health, "AiDj", ProviderProtocol.DETAIL, transportError, now);
        ProviderClient.recordResponseFailure(health, "AiDj", ProviderProtocol.DETAIL, transportError, now);
        ProviderClient.recordResponseFailure(health, "AiDj", ProviderProtocol.DETAIL, emptyTitle, now);
        assertEquals(0, health.retryAfter("AiDj", now));

        ProviderClient.recordResponseFailure(health, "AiDj", ProviderProtocol.DETAIL, transportError, now);
        assertEquals(ProviderHealthPolicy.COOLDOWN_MS, health.retryAfter("AiDj", now));
    }

    @Test
    public void emptyEpisodesMessageOutsideDetailStillCountsAsFailure() {
        ProviderHealthPolicy health = new ProviderHealthPolicy();
        ProviderException error = new ProviderException("Provider error: 分集为空");
        long now = 1_000L;

        for (int attempt = 0; attempt < ProviderHealthPolicy.FAILURE_LIMIT; attempt++) {
            ProviderClient.recordResponseFailure(health, "AiDj", ProviderProtocol.SEARCH, error, now);
        }

        assertEquals(ProviderHealthPolicy.COOLDOWN_MS, health.retryAfter("AiDj", now));
    }

    @Test
    public void pipeExecutorHasBoundedThreadsAndQueue() throws Exception {
        Field field = ProviderClient.class.getDeclaredField("PIPE_EXECUTOR");
        field.setAccessible(true);
        ThreadPoolExecutor executor = (ThreadPoolExecutor) field.get(null);

        assertEquals(8, executor.getMaximumPoolSize());
        assertEquals(64, executor.getQueue().remainingCapacity());
        assertTrue(executor.allowsCoreThreadTimeOut());
    }
}
