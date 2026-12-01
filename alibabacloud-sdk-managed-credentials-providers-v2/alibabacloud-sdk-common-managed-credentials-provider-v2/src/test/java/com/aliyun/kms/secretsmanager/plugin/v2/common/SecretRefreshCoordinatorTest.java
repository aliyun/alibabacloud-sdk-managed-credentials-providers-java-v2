package com.aliyun.kms.secretsmanager.plugin.v2.common;

import org.junit.After;
import org.junit.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * {@link SecretRefreshCoordinator} 的单元测试：单飞、失败窗口、成功不复用与等待上界。
 *
 * <p>用真实的单调时钟，窗口取 30ms 并把到期用例睡到 60ms 以上，避免注入时钟抽象。</p>
 */
public class SecretRefreshCoordinatorTest {

    private static final long FAILURE_MEMO_MILLIS = 30L;
    private static final long EXPIRED_SLEEP_MILLIS = 60L;
    private static final long WAIT_BOUND_MILLIS = 40L;

    private static final BooleanSupplier QUOTA = () -> true;

    private final SecretRefreshCoordinator coordinator =
            new SecretRefreshCoordinator(FAILURE_MEMO_MILLIS);

    @After
    public void clearInterrupt() {
        Thread.interrupted();
    }

    private static void sleep(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }

    @Test
    public void startedRequestTakesTheSlot() {
        assertEquals(SecretRefreshCoordinator.RequestResult.STARTED,
                coordinator.requestRefresh(QUOTA));
    }

    @Test
    public void secondRequestIsInFlightAndDoesNotConsultQuota() {
        assertEquals(SecretRefreshCoordinator.RequestResult.STARTED,
                coordinator.requestRefresh(QUOTA));
        AtomicInteger quotaChecks = new AtomicInteger();

        assertEquals(SecretRefreshCoordinator.RequestResult.IN_FLIGHT,
                coordinator.requestRefresh(() -> {
                    quotaChecks.incrementAndGet();
                    return true;
                }));
        assertEquals(SecretRefreshCoordinator.RequestResult.IN_FLIGHT,
                coordinator.requestRetry(() -> {
                    quotaChecks.incrementAndGet();
                    return true;
                }));
        assertEquals("an in-flight refresh already covers the caller, so no token is taken",
                0, quotaChecks.get());
    }

    @Test
    public void successDoesNotSuppressTheNextRetry() {
        coordinator.requestRetry(QUOTA);
        coordinator.complete(true);
        AtomicInteger quotaChecks = new AtomicInteger();

        assertEquals("a successful refresh says nothing about the failed request's credentials",
                SecretRefreshCoordinator.RequestResult.STARTED,
                coordinator.requestRetry(() -> {
                    quotaChecks.incrementAndGet();
                    return true;
                }));
        assertEquals("the new refresh must take another token", 1, quotaChecks.get());
        coordinator.complete(false);
    }

    @Test
    public void failureIsReusedWithinTheMemoWindow() {
        coordinator.requestRetry(QUOTA);
        coordinator.complete(false);

        assertEquals(SecretRefreshCoordinator.RequestResult.FAILED_RECENTLY,
                coordinator.requestRetry(QUOTA));
    }

    @Test
    public void failureExpiresAfterTheMemoWindow() throws Exception {
        coordinator.requestRetry(QUOTA);
        coordinator.complete(false);
        sleep(EXPIRED_SLEEP_MILLIS);

        assertEquals(SecretRefreshCoordinator.RequestResult.STARTED,
                coordinator.requestRetry(QUOTA));
    }

    @Test
    public void blockingRequestIgnoresTheFailureMemo() {
        coordinator.requestRefresh(QUOTA);
        coordinator.complete(false);

        assertEquals("the blocking API is an explicit refresh request, not a retry",
                SecretRefreshCoordinator.RequestResult.STARTED,
                coordinator.requestRefresh(QUOTA));
        coordinator.complete(false);
    }

    @Test
    public void blockingRequestIsThrottledWithoutQuota() {
        assertEquals(SecretRefreshCoordinator.RequestResult.THROTTLED,
                coordinator.requestRefresh(() -> false));
    }

    @Test
    public void retryIsThrottledWithoutQuotaOrRecentResult() {
        assertEquals(SecretRefreshCoordinator.RequestResult.THROTTLED,
                coordinator.requestRetry(() -> false));
    }

    @Test
    public void awaitCompletionReturnsWhenTheRefreshCompletes() throws Exception {
        coordinator.requestRefresh(QUOTA);
        Thread refresher = new Thread(() -> {
            try {
                sleep(40L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            coordinator.complete(true);
        }, "coordinator-refresher");
        refresher.setDaemon(true);
        refresher.start();

        long start = System.nanoTime();
        coordinator.awaitCompletion(2_000L);
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        refresher.join(2_000L);

        assertTrue("the waiter must observe the completion, got " + elapsed + "ms",
                elapsed >= 20L);
    }

    @Test
    public void awaitCompletionGivesUpAfterTheBound() {
        coordinator.requestRefresh(QUOTA);

        long start = System.nanoTime();
        coordinator.awaitCompletion(WAIT_BOUND_MILLIS);
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue("the wait must honour its bound, got " + elapsed + "ms",
                elapsed >= WAIT_BOUND_MILLIS - 10L);
        coordinator.complete(false);
    }

    @Test
    public void awaitCompletionRestoresTheInterruptFlag() {
        coordinator.requestRefresh(QUOTA);
        Thread.currentThread().interrupt();

        long start = System.nanoTime();
        coordinator.awaitCompletion(2_000L);
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue("an interrupt must end the wait immediately, got " + elapsed + "ms",
                elapsed < 1_000L);
        assertTrue("the interrupt status must be preserved", Thread.currentThread().isInterrupted());
        coordinator.complete(false);
    }
}