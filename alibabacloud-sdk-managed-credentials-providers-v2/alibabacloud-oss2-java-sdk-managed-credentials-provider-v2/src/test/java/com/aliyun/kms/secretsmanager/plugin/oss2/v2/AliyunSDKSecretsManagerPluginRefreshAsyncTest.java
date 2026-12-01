package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPlugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPluginsManager;
import com.aliyuncs.kms.secretsmanager.client.v2.SecretCacheClient;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link AliyunSDKSecretsManagerPlugin#refreshSecretInfoAsync} 的行为：不阻塞调用线程、
 * 单飞复用、失败/限流快速失败。
 *
 * <p>直接驱动 common 的插件，用可控的 {@link SecretCacheClient} 模拟 KMS 往返。</p>
 */
public class AliyunSDKSecretsManagerPluginRefreshAsyncTest {

    private static final String SECRET_NAME = "refresh-async-secret";
    private static final long ASYNC_RETURN_BOUND_MILLIS = 1_000L;
    /** 大于 REFRESH_SETTLE_MILLIS，留出调度余量。 */
    private static final long SETTLE_WAIT_MILLIS = 350L;

    private Field pluginInstanceField;
    private Object previousPluginInstance;
    private AliyunSDKSecretsManagerPlugin plugin;

    @Before
    public void setUp() throws Exception {
        CommonLoggerTestSupport.register();
        pluginInstanceField = AliyunSDKSecretsManagerPluginsManager.class
                .getDeclaredField("pluginInstance");
        pluginInstanceField.setAccessible(true);
        previousPluginInstance = pluginInstanceField.get(null);
        plugin = new AliyunSDKSecretsManagerPlugin();
    }

    @After
    public void tearDown() throws Exception {
        plugin.shutdown();
        pluginInstanceField.set(null, previousPluginInstance);
    }

    @Test
    public void asyncRefreshDoesNotBlockTheCaller() throws Exception {
        FakeClient client = new FakeClient(true, null);
        injectClient(client);

        long start = System.nanoTime();
        assertTrue("the caller must be told to retry", plugin.refreshSecretInfoAsync(SECRET_NAME));
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue("refreshSecretInfoAsync must return without waiting for KMS, got " + elapsed + "ms",
                elapsed < ASYNC_RETURN_BOUND_MILLIS);
        assertTrue("the refresh must run on the plugin executor", client.entered.await(5, TimeUnit.SECONDS));
        assertEquals("exactly one KMS call", 1, client.calls.get());

        client.release.countDown();
        Thread.sleep(SETTLE_WAIT_MILLIS);

        assertEquals("one request must cause exactly one KMS call", 1, client.calls.get());
    }

    /**
     * 回归用例：一次成功刷新之后紧跟的 AK 过期重试，必须重新读 KMS。
     *
     * <p>插件先缓存了失效 AK（成功刷新），随后 KMS 侧才恢复。此时“最近刷新成功”并不
     * 意味着本次失败请求的凭据已更新；用成功时间窗抑制刷新会让重试继续签失效 AK。</p>
     */
    @Test
    public void aRecentSuccessDoesNotSuppressTheRetryRefresh() throws Exception {
        FakeClient client = new FakeClient(false, null);
        injectClient(client);

        plugin.refreshSecretInfo(SECRET_NAME);
        assertEquals("the explicit refresh ran", 1, client.calls.get());

        assertTrue("the retry must be allowed to read KMS again",
                plugin.refreshSecretInfoAsync(SECRET_NAME));
        awaitCalls(client, 2);
    }

    @Test
    public void asyncRefreshFailsFastWhenThrottled() throws Exception {
        FakeClient client = new FakeClient(false, null);
        injectClient(client);
        drainQuota();

        long start = System.nanoTime();
        assertFalse("no quota means the retry would re-sign with the rejected AK",
                plugin.refreshSecretInfoAsync(SECRET_NAME));
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue("a throttled request must fail fast, got " + elapsed + "ms",
                elapsed < ASYNC_RETURN_BOUND_MILLIS);
        assertEquals("a throttled request must not call KMS", 0, client.calls.get());
    }

    @Test
    public void asyncRefreshFailsFastAfterAKmsFailure() throws Exception {
        FakeClient client = new FakeClient(false, new IllegalStateException("kms down"));
        injectClient(client);

        assertTrue("this call started the refresh", plugin.refreshSecretInfoAsync(SECRET_NAME));
        awaitCalls(client, 1);
        Thread.sleep(100L);

        assertFalse("a just-failed refresh must not be retried immediately",
                plugin.refreshSecretInfoAsync(SECRET_NAME));
        assertEquals("the failed refresh must not be repeated", 1, client.calls.get());
    }

    /**
     * 回归：{@code refreshNow} 返回 {@code false} 表示刷新失败——KMS 异常已被它吞掉，
     * 只有返回值能传递结果。协调器必须按失败记录，后续重试在失败备忘窗口内快速失败。
     */
    @Test
    public void asyncRefreshFailsFastAfterRefreshNowReturnsFalse() throws Exception {
        FakeClient client = new FakeClient(false, null, false);
        injectClient(client);

        assertTrue("this call started the refresh", plugin.refreshSecretInfoAsync(SECRET_NAME));
        awaitCalls(client, 1);
        Thread.sleep(100L);

        assertFalse("a refresh that returned false must arm the failure memo",
                plugin.refreshSecretInfoAsync(SECRET_NAME));
        assertEquals("the failed refresh must not be repeated", 1, client.calls.get());
    }

    /**
     * 回归：阻塞入口同样要把 {@code false} 记为失败。否则成功记录会清掉失败备忘，
     * 紧跟的一次重试会立刻重新读 KMS。
     */
    @Test
    public void blockingRefreshArmsFailureMemoWhenRefreshNowReturnsFalse() throws Exception {
        FakeClient client = new FakeClient(false, null, false);
        injectClient(client);

        plugin.refreshSecretInfo(SECRET_NAME);
        assertEquals(1, client.calls.get());

        assertFalse("a refresh that returned false must arm the failure memo",
                plugin.refreshSecretInfoAsync(SECRET_NAME));
        assertEquals("the failed refresh must not be repeated", 1, client.calls.get());
    }

    @Test
    public void asyncRefreshReturnsFalseAfterShutdown() throws Exception {
        FakeClient client = new FakeClient(false, null);
        injectClient(client);
        plugin.shutdown();

        assertFalse("a closed plugin cannot refresh", plugin.refreshSecretInfoAsync(SECRET_NAME));
        assertEquals(0, client.calls.get());
    }

    @Test
    public void syncRefreshPropagatesKmsFailure() throws Exception {
        FakeClient client = new FakeClient(false, new IllegalStateException("kms down"));
        injectClient(client);

        try {
            plugin.refreshSecretInfo(SECRET_NAME);
            fail("the blocking API must keep propagating KMS failures");
        } catch (IllegalStateException expected) {
            assertEquals("kms down", expected.getMessage());
        }
        assertEquals(1, client.calls.get());
    }

    @Test
    public void syncRefreshReturnsWithoutKmsWhenThrottled() throws Exception {
        FakeClient client = new FakeClient(false, null);
        injectClient(client);
        drainQuota();

        plugin.refreshSecretInfo(SECRET_NAME);

        assertEquals("a throttled blocking refresh must not call KMS", 0, client.calls.get());
    }

    private void injectClient(SecretCacheClient client) throws Exception {
        Field field = AliyunSDKSecretsManagerPlugin.class.getDeclaredField("secretCacheClient");
        field.setAccessible(true);
        field.set(plugin, client);
    }

    /** 在不触达客户端的情况下耗尽全部五个令牌。 */
    private void drainQuota() throws Exception {
        Method judge = AliyunSDKSecretsManagerPlugin.class
                .getDeclaredMethod("judgeRefreshSecretInfo", String.class);
        judge.setAccessible(true);
        for (int i = 0; i < 5; i++) {
            assertTrue("token " + (i + 1) + " must be available", (Boolean) judge.invoke(plugin, SECRET_NAME));
        }
        assertFalse("the bucket must now be empty", (Boolean) judge.invoke(plugin, SECRET_NAME));
    }

    private static void awaitCalls(FakeClient client, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (client.calls.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(10L);
        }
        assertEquals(expected, client.calls.get());
    }

    private static final class FakeClient extends SecretCacheClient {

        private final AtomicInteger calls = new AtomicInteger();
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final boolean blocking;
        private final RuntimeException failure;
        private final boolean result;

        private FakeClient(boolean blocking, RuntimeException failure) {
            this(blocking, failure, true);
        }

        private FakeClient(boolean blocking, RuntimeException failure, boolean result) {
            this.blocking = blocking;
            this.failure = failure;
            this.result = result;
        }

        @Override
        public boolean refreshNow(String secretName) throws InterruptedException {
            calls.incrementAndGet();
            entered.countDown();
            if (blocking) {
                release.await(5, TimeUnit.SECONDS);
            }
            if (failure != null) {
                throw failure;
            }
            return result;
        }

        @Override
        public void close() {
        }
    }
}