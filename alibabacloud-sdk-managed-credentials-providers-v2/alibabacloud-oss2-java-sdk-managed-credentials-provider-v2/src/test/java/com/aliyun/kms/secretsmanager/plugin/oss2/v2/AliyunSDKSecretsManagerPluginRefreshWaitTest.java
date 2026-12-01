package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPlugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPluginsManager;
import com.aliyuncs.kms.secretsmanager.client.v2.SecretCacheClient;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 验证同一 secret 的并发刷新被合并为一次在飞刷新：未发起的调用者等待该次刷新的结果，
 * 而不是各自再打一次 KMS；等待有上界。
 *
 * <p>直接驱动 common 的 {@link AliyunSDKSecretsManagerPlugin}，用阻塞的
 * {@link SecretCacheClient} 模拟在飞刷新。</p>
 */
public class AliyunSDKSecretsManagerPluginRefreshWaitTest {

    private static final String SECRET_NAME = "refresh-wait-secret";
    private static final int WAITERS = 4;
    private static final long WAIT_BOUND_MILLIS = 1000L;

    private Field pluginInstanceField;
    private Object previousPluginInstance;
    private AliyunSDKSecretsManagerPlugin plugin;

    @Before
    public void setUp() throws Exception {
        pluginInstanceField = AliyunSDKSecretsManagerPluginsManager.class
                .getDeclaredField("pluginInstance");
        pluginInstanceField.setAccessible(true);
        previousPluginInstance = pluginInstanceField.get(null);
        plugin = new AliyunSDKSecretsManagerPlugin();
    }

    @After
    public void tearDown() throws Exception {
        pluginInstanceField.set(null, previousPluginInstance);
    }

    @Test
    public void concurrentCallersShareOneInFlightRefresh() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger refreshCalls = new AtomicInteger();
        injectClient(blockingClient(entered, release, refreshCalls));

        Thread winner = startCaller("refresh-winner");
        assertTrue("the first caller must enter refreshNow", entered.await(5, TimeUnit.SECONDS));

        long[] waiterElapsed = new long[WAITERS];
        List<Thread> waiters = new ArrayList<Thread>();
        for (int i = 0; i < WAITERS; i++) {
            final int index = i;
            Thread thread = new Thread(() -> {
                long start = System.nanoTime();
                plugin.refreshSecretInfo(SECRET_NAME);
                waiterElapsed[index] =
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            }, "refresh-waiter-" + i);
            thread.setDaemon(true);
            thread.start();
            waiters.add(thread);
        }
        Thread.sleep(100L);
        for (Thread waiter : waiters) {
            assertTrue("a concurrent caller must wait while a refresh is in flight",
                    waiter.isAlive());
        }
        assertEquals("only one KMS call may run for the same secret", 1, refreshCalls.get());

        release.countDown();
        joinAll(waiters);
        joinAll(java.util.Collections.singletonList(winner));

        assertEquals("waiters must not start a second refresh", 1, refreshCalls.get());
        for (long elapsed : waiterElapsed) {
            assertTrue("waiter must observe the in-flight refresh, got " + elapsed + "ms",
                    elapsed >= 100L);
        }
    }

    @Test
    public void deniedCallerGivesUpAfterTheWaitBound() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger refreshCalls = new AtomicInteger();
        injectClient(blockingClient(entered, release, refreshCalls));

        Thread winner = startCaller("refresh-winner");
        assertTrue("the first caller must enter refreshNow", entered.await(5, TimeUnit.SECONDS));

        AtomicLong waiterElapsed = new AtomicLong(-1L);
        Thread waiter = new Thread(() -> {
            long start = System.nanoTime();
            plugin.refreshSecretInfo(SECRET_NAME);
            waiterElapsed.set(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        }, "refresh-waiter");
        waiter.start();

        waiter.join(WAIT_BOUND_MILLIS + 1500L);
        assertFalse("a hung refresh must not block the caller past the wait bound",
                waiter.isAlive());
        assertTrue("waiter must respect the bound, got " + waiterElapsed.get() + "ms",
                waiterElapsed.get() >= WAIT_BOUND_MILLIS - 20L);
        assertEquals("the waiter must never call KMS on its own", 1, refreshCalls.get());
        assertTrue("the in-flight refresh is still blocked, so this was a timeout",
                winner.isAlive());

        release.countDown();
        joinAll(java.util.Collections.singletonList(winner));
    }

    private void injectClient(SecretCacheClient client) throws Exception {
        Field field = AliyunSDKSecretsManagerPlugin.class.getDeclaredField("secretCacheClient");
        field.setAccessible(true);
        field.set(plugin, client);
    }

    private static SecretCacheClient blockingClient(final CountDownLatch entered,
                                                    final CountDownLatch release,
                                                    final AtomicInteger refreshCalls) {
        return new SecretCacheClient() {
            @Override
            public boolean refreshNow(String secretName) throws InterruptedException {
                refreshCalls.incrementAndGet();
                entered.countDown();
                release.await();
                return true;
            }
        };
    }

    private Thread startCaller(String name) {
        Thread thread = new Thread(() -> plugin.refreshSecretInfo(SECRET_NAME), name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void joinAll(List<Thread> threads) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        for (Thread thread : threads) {
            long remaining = deadline - System.nanoTime();
            thread.join(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining)));
            assertFalse("caller thread must finish", thread.isAlive());
        }
    }
}