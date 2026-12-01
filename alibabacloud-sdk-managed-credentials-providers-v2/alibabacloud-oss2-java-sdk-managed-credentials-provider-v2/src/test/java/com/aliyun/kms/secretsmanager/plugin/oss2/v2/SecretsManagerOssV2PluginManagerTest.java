package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.SecretsManagerOssV2Plugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AKExpireHandler;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPlugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPluginsManager;
import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.OSSAsyncClientBuilder;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.aliyun.sdk.service.oss2.OSSDualClient;
import com.aliyun.sdk.service.oss2.OSSDualClientBuilder;
import com.aliyun.sdk.service.oss2.retry.Retryer;
import com.aliyuncs.kms.secretsmanager.client.v2.exception.CacheSecretException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * {@link SecretsManagerOssV2PluginManager} 的单元测试：重载委托、初始化与双重检查锁定。
 *
 * <p>在 JDK 19 及以上运行需追加 JVM 参数 {@code -Dnet.bytebuddy.experimental=true}：
 * 本模块依赖 mockito-inline 3.12.4，其 byte-buddy 1.11.13 内嵌 ASM 仅支持到类文件
 * major 版本 62（Java 18）；mock 类型层级包含 JDK 19+ 编译的类时 mock 创建失败。</p>
 */
public class SecretsManagerOssV2PluginManagerTest {

    private static final Field PLUGIN_FIELD = pluginField();

    private SecretsManagerOssV2Plugin mockOssPlugin;

    private static Field pluginField() {
        try {
            Field field = SecretsManagerOssV2PluginManager.class.getDeclaredField("ossV2Plugin");
            field.setAccessible(true);
            return field;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void setPlugin(SecretsManagerOssV2Plugin plugin) {
        try {
            PLUGIN_FIELD.set(null, plugin);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    @Before
    public void setUp() {
        mockOssPlugin = mock(SecretsManagerOssV2Plugin.class);
        setPlugin(mockOssPlugin);
    }

    @After
    public void tearDown() {
        setPlugin(null);
    }

    @Test
    public void getClientBuilderOverloadDelegates() throws Exception {
        OSSClientBuilder builder = mock(OSSClientBuilder.class);
        OSSClient client = mock(OSSClient.class);
        when(mockOssPlugin.getOssV2Client(builder, "my-secret",
                (AKExpireHandler<Exception>) null)).thenReturn(client);

        assertSame(client, SecretsManagerOssV2PluginManager.getOssV2Client(builder, "my-secret"));
    }

    @Test
    public void getClientBuilderRetryerOverloadDelegates() throws Exception {
        OSSClientBuilder builder = mock(OSSClientBuilder.class);
        Retryer retryer = mock(Retryer.class);
        OSSClient client = mock(OSSClient.class);
        when(mockOssPlugin.getOssV2Client(builder, "my-secret", retryer, 4,
                (AKExpireHandler<Exception>) null)).thenReturn(client);

        assertSame(client, SecretsManagerOssV2PluginManager
                .getOssV2Client(builder, "my-secret", retryer, 4));
    }

    @Test
    public void getAsyncClientBuilderOverloadDelegates() throws Exception {
        OSSAsyncClientBuilder builder = mock(OSSAsyncClientBuilder.class);
        OSSAsyncClient client = mock(OSSAsyncClient.class);
        when(mockOssPlugin.getOssV2AsyncClient(builder, "my-secret",
                (AKExpireHandler<Exception>) null)).thenReturn(client);

        assertSame(client, SecretsManagerOssV2PluginManager
                .getOssV2AsyncClient(builder, "my-secret"));
    }

    @Test
    public void getAsyncClientBuilderRetryerOverloadDelegates() throws Exception {
        OSSAsyncClientBuilder builder = mock(OSSAsyncClientBuilder.class);
        Retryer retryer = mock(Retryer.class);
        OSSAsyncClient client = mock(OSSAsyncClient.class);
        when(mockOssPlugin.getOssV2AsyncClient(builder, "my-secret", retryer, 4,
                (AKExpireHandler<Exception>) null)).thenReturn(client);

        assertSame(client, SecretsManagerOssV2PluginManager
                .getOssV2AsyncClient(builder, "my-secret", retryer, 4));
    }

    @Test
    public void getClientWithCustomHandlerDelegates() throws Exception {
        AKExpireHandler<Exception> handler = mock(AKExpireHandler.class);
        OSSClientBuilder builder = mock(OSSClientBuilder.class);
        Retryer retryer = mock(Retryer.class);
        OSSClient byBuilder = mock(OSSClient.class);
        OSSClient byRetryer = mock(OSSClient.class);
        when(mockOssPlugin.getOssV2Client(builder, "my-secret", handler)).thenReturn(byBuilder);
        when(mockOssPlugin.getOssV2Client(builder, "my-secret", retryer, 4, handler))
                .thenReturn(byRetryer);

        assertSame(byBuilder, SecretsManagerOssV2PluginManager
                .getOssV2Client(builder, "my-secret", handler));
        assertSame(byRetryer, SecretsManagerOssV2PluginManager
                .getOssV2Client(builder, "my-secret", retryer, 4, handler));
    }

    @Test
    public void getAsyncClientWithCustomHandlerDelegates() throws Exception {
        AKExpireHandler<Exception> handler = mock(AKExpireHandler.class);
        OSSAsyncClientBuilder builder = mock(OSSAsyncClientBuilder.class);
        Retryer retryer = mock(Retryer.class);
        OSSAsyncClient byBuilder = mock(OSSAsyncClient.class);
        OSSAsyncClient byRetryer = mock(OSSAsyncClient.class);
        when(mockOssPlugin.getOssV2AsyncClient(builder, "my-secret", handler))
                .thenReturn(byBuilder);
        when(mockOssPlugin.getOssV2AsyncClient(builder, "my-secret", retryer, 4, handler))
                .thenReturn(byRetryer);

        assertSame(byBuilder, SecretsManagerOssV2PluginManager
                .getOssV2AsyncClient(builder, "my-secret", handler));
        assertSame(byRetryer, SecretsManagerOssV2PluginManager
                .getOssV2AsyncClient(builder, "my-secret", retryer, 4, handler));
    }

    @Test
    public void getDualClientDelegates() throws Exception {
        OSSDualClientBuilder builder = mock(OSSDualClientBuilder.class);
        Retryer retryer = mock(Retryer.class);
        AKExpireHandler<Exception> handler = mock(AKExpireHandler.class);
        OSSDualClient byBuilder = mock(OSSDualClient.class);
        when(mockOssPlugin.getOssV2DualClient(builder, "my-secret", retryer, 4, handler))
                .thenReturn(byBuilder);

        assertSame(byBuilder, SecretsManagerOssV2PluginManager
                .getOssV2DualClient(builder, "my-secret", retryer, 4, handler));
    }

    @Test
    public void closeClientDelegates() throws Exception {
        OSSClient client = mock(OSSClient.class);

        SecretsManagerOssV2PluginManager.closeOssV2Client(client, "my-secret");

        verify(mockOssPlugin).closeOssV2Client(client, "my-secret");
    }

    @Test
    public void closeAsyncClientDelegates() throws Exception {
        OSSAsyncClient client = mock(OSSAsyncClient.class);

        SecretsManagerOssV2PluginManager.closeOssV2AsyncClient(client, "my-secret");

        verify(mockOssPlugin).closeOssV2AsyncClient(client, "my-secret");
    }

    @Test
    public void publicConstructorIsUsable() {
        assertNotNull(new SecretsManagerOssV2PluginManager());
    }

    @Test
    public void destroyNullDoesNothing() throws IOException {
        setPlugin(null);
        SecretsManagerOssV2PluginManager.destroy();
    }

    @Test
    public void destroyNonNullDelegates() throws IOException {
        SecretsManagerOssV2PluginManager.destroy();
        verify(mockOssPlugin).destroy();
    }

    @Test
    public void initInitializesOnceAndReusesPlugin() throws Exception {
        setPlugin(null);
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        OSSClient client = mock(OSSClient.class);

        try (MockedStatic<AliyunSDKSecretsManagerPluginsManager> mockedManager =
                     mockStatic(AliyunSDKSecretsManagerPluginsManager.class)) {
            mockedManager.when(() -> AliyunSDKSecretsManagerPluginsManager.init(any())).then(inv -> null);
            mockedManager.when(AliyunSDKSecretsManagerPluginsManager::getSecretsManagerPlugin)
                    .thenReturn(secretsManagerPlugin);

            SecretsManagerOssV2PluginManager.closeOssV2Client(client, "my-secret");
            SecretsManagerOssV2PluginManager.closeOssV2Client(client, "my-secret");

            mockedManager.verify(() -> AliyunSDKSecretsManagerPluginsManager.init(any()), times(1));
            assertNotNull(PLUGIN_FIELD.get(null));
            verify(secretsManagerPlugin, times(2))
                    .closeSecretsManagerPluginUpdaterAndClient(null, client);
        }
    }

    @Test
    public void initCacheSecretExceptionWrapped() throws Exception {
        setPlugin(null);

        try (MockedStatic<AliyunSDKSecretsManagerPluginsManager> mockedManager =
                     mockStatic(AliyunSDKSecretsManagerPluginsManager.class)) {
            mockedManager.when(() -> AliyunSDKSecretsManagerPluginsManager.init(any()))
                    .thenThrow(new CacheSecretException("bad config"));

            OSSClient client = mock(OSSClient.class);
            try {
                SecretsManagerOssV2PluginManager.closeOssV2Client(client, "my-secret");
                fail("expected RuntimeException");
            } catch (RuntimeException e) {
                assertTrue(e.getCause() instanceof CacheSecretException);
                assertEquals("bad config", e.getCause().getMessage());
            }
        }
    }

    @Test
    public void doubleCheckedLockingSkipsInitWhenPluginSetWhileWaiting() throws Exception {
        setPlugin(null);

        final CountDownLatch holderHasLock = new CountDownLatch(1);
        final CountDownLatch releaseHolder = new CountDownLatch(1);
        Thread holder = new Thread(new Runnable() {
            @Override
            public void run() {
                synchronized (SecretsManagerOssV2PluginManager.class) {
                    holderHasLock.countDown();
                    try {
                        releaseHolder.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }, "dcl-holder");
        holder.start();
        assertTrue(holderHasLock.await(5, TimeUnit.SECONDS));

        final SecretsManagerOssV2Plugin injected = mock(SecretsManagerOssV2Plugin.class);
        final OSSClient client = mock(OSSClient.class);
        final AtomicReference<Object> result = new AtomicReference<Object>();
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SecretsManagerOssV2PluginManager.closeOssV2Client(client, "s");
                    result.set(Boolean.TRUE);
                } catch (Throwable t) {
                    failure.set(t);
                }
            }
        }, "dcl-worker");
        worker.start();

        waitUntilBlocked(worker);
        setPlugin(injected);
        releaseHolder.countDown();

        worker.join(5000);
        holder.join(5000);
        assertFalse("worker did not finish", worker.isAlive());
        if (failure.get() != null) {
            throw new AssertionError("worker failed", failure.get());
        }
        assertNotNull(result.get());
        assertSame("inner check must not replace the plugin", injected, PLUGIN_FIELD.get(null));
        verify(injected).closeOssV2Client(client, "s");
    }

    private static void waitUntilBlocked(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (thread.getState() == Thread.State.BLOCKED) {
                return;
            }
            Thread.sleep(5);
        }
        fail("worker never blocked on the manager monitor; state=" + thread.getState());
    }
}