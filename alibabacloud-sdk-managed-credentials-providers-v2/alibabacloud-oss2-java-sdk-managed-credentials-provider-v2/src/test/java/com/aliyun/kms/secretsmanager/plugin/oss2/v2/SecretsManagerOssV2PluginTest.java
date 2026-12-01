package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.OssV2PluginCredentialUpdater;
import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.OssV2PluginRetryer;
import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.SecretsManagerOssV2Plugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AKExpireHandler;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPlugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.SecretsManagerPluginCredentialUpdater;
import com.aliyun.kms.secretsmanager.plugin.v2.common.auth.SecretsManagerPluginCredentials;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.CredentialsUtils;
import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.OSSAsyncClientBuilder;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.aliyun.sdk.service.oss2.OSSDualClient;
import com.aliyun.sdk.service.oss2.OSSDualClientBuilder;
import com.aliyun.sdk.service.oss2.credentials.Credentials;
import com.aliyun.sdk.service.oss2.credentials.CredentialsProvider;
import com.aliyun.sdk.service.oss2.retry.Retryer;
import com.aliyun.sdk.service.oss2.retry.StandardRetryer;
import com.aliyuncs.kms.secretsmanager.client.v2.model.SecretInfo;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.slf4j.Logger;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * {@link SecretsManagerOssV2Plugin} 的单元测试：构建重载、重试器组合、updater 注册与代理行为。
 *
 * <p>在 JDK 19 及以上运行需追加 JVM 参数 {@code -Dnet.bytebuddy.experimental=true}：
 * 本模块依赖 mockito-inline 3.12.4，其 byte-buddy 1.11.13 内嵌 ASM 仅支持到类文件
 * major 版本 62（Java 18）；mock 类型层级包含 JDK 19+ 编译的类时 mock 创建失败。</p>
 */
public class SecretsManagerOssV2PluginTest {

    private AliyunSDKSecretsManagerPlugin mockSecretsManagerPlugin;
    private MockedStatic<CredentialsUtils> mockedUtils;
    private MockedStatic<OSSClient> mockedOssClient;
    private MockedStatic<OSSAsyncClient> mockedOssAsyncClient;
    private MockedStatic<OSSDualClient> mockedOssDualClient;
    private SecretsManagerPluginCredentials pluginCreds;

    @BeforeClass
    public static void registerPluginLogger() {
        CommonLoggerTestSupport.register();
    }

    @Before
    public void setUp() {
        mockSecretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        pluginCreds = mock(SecretsManagerPluginCredentials.class);
        when(pluginCreds.getAccessKeyId()).thenReturn("ak");
        when(pluginCreds.getAccessKeySecret()).thenReturn("sk");

        mockedUtils = mockStatic(CredentialsUtils.class);
        mockedUtils.when(() -> CredentialsUtils.generateCredentialsBySecret(anyString()))
                .thenReturn(pluginCreds);
        mockedOssClient = mockStatic(OSSClient.class);
        mockedOssAsyncClient = mockStatic(OSSAsyncClient.class);
        mockedOssDualClient = mockStatic(OSSDualClient.class);
    }

    @After
    public void tearDown() {
        mockedOssDualClient.close();
        mockedOssAsyncClient.close();
        mockedOssClient.close();
        mockedUtils.close();
    }

    private void stubSecret() throws Exception {
        when(mockSecretsManagerPlugin.getSecretName(anyString())).thenReturn("real-secret");
        SecretInfo secretInfo = new SecretInfo();
        secretInfo.setSecretName("real-secret");
        secretInfo.setSecretValue("{\"AccessKeyId\":\"ak\",\"AccessKeySecret\":\"sk\"}");
        when(mockSecretsManagerPlugin.getSecretInfo("real-secret")).thenReturn(secretInfo);
    }

    private OSSClientBuilder syncBuilder(OSSClient inner) throws Exception {
        OSSClientBuilder builder = mock(OSSClientBuilder.class);
        when(builder.credentialsProvider(any(CredentialsProvider.class))).thenReturn(builder);
        when(builder.retryer(any(Retryer.class))).thenReturn(builder);
        when(builder.region(anyString())).thenReturn(builder);
        when(builder.endpoint(anyString())).thenReturn(builder);
        when(builder.build()).thenReturn(inner);
        return builder;
    }

    private OSSAsyncClientBuilder asyncBuilder(OSSAsyncClient inner) throws Exception {
        OSSAsyncClientBuilder builder = mock(OSSAsyncClientBuilder.class);
        when(builder.credentialsProvider(any(CredentialsProvider.class))).thenReturn(builder);
        when(builder.retryer(any(Retryer.class))).thenReturn(builder);
        when(builder.region(anyString())).thenReturn(builder);
        when(builder.endpoint(anyString())).thenReturn(builder);
        when(builder.build()).thenReturn(inner);
        return builder;
    }

    private OSSDualClientBuilder dualBuilder(OSSDualClient inner) throws Exception {
        OSSDualClientBuilder builder = mock(OSSDualClientBuilder.class);
        when(builder.credentialsProvider(any(CredentialsProvider.class))).thenReturn(builder);
        when(builder.retryer(any(Retryer.class))).thenReturn(builder);
        when(builder.region(anyString())).thenReturn(builder);
        when(builder.endpoint(anyString())).thenReturn(builder);
        when(builder.build()).thenReturn(inner);
        return builder;
    }

    @Test
    public void testNoArgConstructorForSpringBean() {
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin();
        plugin.setSecretsManagerPlugin(mockSecretsManagerPlugin);
        assertNotNull(plugin);
    }

    @Test
    public void testConstructorInjection() {
        assertNotNull(new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin));
    }

    @Test
    public void transportTheEvictorCannotResolveWarnsOnce() throws Exception {
        resetEvictionWarningLatch();
        List<String> warnings = new ArrayList<String>();
        Logger logger = mock(Logger.class, recordingAnswer(warnings));
        CommonLoggerTestSupport.register(logger);
        try {
            stubSecret();
            OSSClientBuilder builder = syncBuilder(mock(OSSClient.class));
            SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin);

            plugin.getOssV2Client(builder, "my-secret");
            plugin.getOssV2Client(builder, "my-secret");

            assertEquals("the advisory must be emitted once per JVM",
                    1, countEvictionWarnings(warnings));
        } finally {
            CommonLoggerTestSupport.register();
        }
    }

    @Test
    public void defaultApache5TransportDoesNotWarnEvictionUnavailable() throws Exception {
        resetEvictionWarningLatch();
        List<String> warnings = new ArrayList<String>();
        Logger logger = mock(Logger.class, recordingAnswer(warnings));
        CommonLoggerTestSupport.register(logger);
        OSSClient inner = null;
        try {
            stubSecret();
            mockedOssClient.when(OSSClient::newBuilder).thenCallRealMethod();
            inner = OSSClient.newBuilder()
                    .region("cn-hangzhou")
                    .credentialsProvider(new CredentialsProvider() {
                        @Override
                        public Credentials getCredentials() {
                            return new Credentials("test-ak", "test-sk");
                        }
                    })
                    .build();
            OSSClientBuilder builder = syncBuilder(inner);
            SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin);

            assertNotNull(plugin.getOssV2Client(builder, "my-secret"));
            assertEquals(0, countEvictionWarnings(warnings));
        } finally {
            CommonLoggerTestSupport.register();
            if (inner != null) {
                inner.close();
            }
        }
    }

    private static org.mockito.stubbing.Answer<Object> recordingAnswer(final List<String> warnings) {
        return invocation -> {
            if ("warn".equals(invocation.getMethod().getName())) {
                warnings.add((String) invocation.getArgument(0));
            }
            return invocation.getMethod().getReturnType() == boolean.class ? Boolean.FALSE : null;
        };
    }

    private static long countEvictionWarnings(List<String> warnings) {
        long count = 0;
        for (String warning : warnings) {
            if (warning != null && warning.startsWith(
                    "OSS v2 transport is not the SDK's Apache5 client")) {
                count++;
            }
        }
        return count;
    }

    private static void resetEvictionWarningLatch() throws Exception {
        Field field = SecretsManagerOssV2Plugin.class
                .getDeclaredField("EVICTION_UNAVAILABLE_WARNING_LOGGED");
        field.setAccessible(true);
        ((AtomicBoolean) field.get(null)).set(false);
    }

    @Test
    public void syncBuilderNullRejected() throws Exception {
        try {
            new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                    .getOssV2Client((OSSClientBuilder) null, "my-secret", null, null);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertEquals("Missing parameter builder", e.getMessage());
        }
    }

    @Test
    public void syncBuilderTwoArgKeepsNativeRetryer() throws Exception {
        stubSecret();
        OSSClient inner = mock(OSSClient.class);
        OSSClientBuilder builder = syncBuilder(inner);

        OSSClient proxy = new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2Client(builder, "my-secret");

        assertNotNull(proxy);
        ArgumentCaptor<Retryer> captor = ArgumentCaptor.forClass(Retryer.class);
        verify(builder).retryer(captor.capture());
        assertTrue(captor.getValue() instanceof OssV2PluginRetryer);

        Field delegateField = OssV2PluginRetryer.class.getDeclaredField("delegate");
        delegateField.setAccessible(true);
        Retryer delegate = (Retryer) delegateField.get(captor.getValue());
        assertTrue("未指定自定义 retryer 时必须回落到 SDK 标准重试器，实际 "
                + delegate.getClass().getName(), delegate instanceof StandardRetryer);
        assertEquals("回落后默认重试预算必须是插件默认值 3",
                3, delegate.maxAttempts());
    }

    @Test
    public void syncBuilderUsesCustomAkExpireHandler() throws Exception {
        stubSecret();
        OSSClient inner = mock(OSSClient.class);
        OSSClientBuilder builder = syncBuilder(inner);
        AKExpireHandler<Exception> handler = mock(AKExpireHandler.class);
        when(handler.judgeAKExpire(any(Exception.class))).thenReturn(false);

        new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2Client(builder, "my-secret", null, null, handler);

        ArgumentCaptor<Retryer> captor = ArgumentCaptor.forClass(Retryer.class);
        verify(builder).retryer(captor.capture());
        Exception error = new RuntimeException("boom");
        captor.getValue().isErrorRetryable(error);
        verify(handler).judgeAKExpire(error);
    }

    /**
     * 仅接收 handler 的便捷重载：组合方式必须与五参数形式完全一致——retryer 与最大尝试
     * 次数均为 null，即安装插件重试器、默认预算 3、调用方的 handler 生效。
     * {@code SecretsManagerOssV2PluginManager.getOssV2Client(builder, secretName, handler)}
     * 委托到的正是本重载。
     */
    @Test
    public void syncBuilderThreeArgHandlerOnlyComposesLikeFiveArg() throws Exception {
        stubSecret();
        OSSClient inner = mock(OSSClient.class);
        OSSClientBuilder builder = syncBuilder(inner);
        AKExpireHandler<Exception> handler = mock(AKExpireHandler.class);
        when(handler.judgeAKExpire(any(Exception.class))).thenReturn(false);

        assertNotNull(new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2Client(builder, "my-secret", handler));

        ArgumentCaptor<Retryer> captor = ArgumentCaptor.forClass(Retryer.class);
        verify(builder).retryer(captor.capture());
        assertTrue(captor.getValue() instanceof OssV2PluginRetryer);
        assertEquals(3, captor.getValue().maxAttempts());
        Exception error = new RuntimeException("boom");
        captor.getValue().isErrorRetryable(error);
        verify(handler).judgeAKExpire(error);
    }

    @Test
    public void syncBuilderDefaultAttemptsWhenNoRetryerAndNoMax() throws Exception {
        stubSecret();
        OSSClient inner = mock(OSSClient.class);
        OSSClientBuilder builder = syncBuilder(inner);

        new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2Client(builder, "my-secret", null, null);

        ArgumentCaptor<Retryer> captor = ArgumentCaptor.forClass(Retryer.class);
        verify(builder).retryer(captor.capture());
        assertTrue(captor.getValue() instanceof OssV2PluginRetryer);
        assertEquals(3, captor.getValue().maxAttempts());
    }

    @Test
    public void syncBuilderExplicitMaxAttempts() throws Exception {
        stubSecret();
        OSSClient inner = mock(OSSClient.class);
        OSSClientBuilder builder = syncBuilder(inner);

        new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2Client(builder, "my-secret", null, 7);

        ArgumentCaptor<Retryer> captor = ArgumentCaptor.forClass(Retryer.class);
        verify(builder).retryer(captor.capture());
        assertTrue(captor.getValue() instanceof OssV2PluginRetryer);
    }

    @Test
    public void syncBuilderUserRetryerComposed() throws Exception {
        stubSecret();
        OSSClient inner = mock(OSSClient.class);
        OSSClientBuilder builder = syncBuilder(inner);
        Retryer userRetryer = mock(Retryer.class);
        when(userRetryer.maxAttempts()).thenReturn(2);

        new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2Client(builder, "my-secret", userRetryer, null);

        ArgumentCaptor<Retryer> captor = ArgumentCaptor.forClass(Retryer.class);
        verify(builder).retryer(captor.capture());
        assertTrue(captor.getValue() instanceof OssV2PluginRetryer);
    }

    @Test
    public void syncBuilderRejectsRetryerWithMaxAttempts() throws Exception {
        stubSecret();
        OSSClientBuilder builder = syncBuilder(mock(OSSClient.class));

        try {
            new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                    .getOssV2Client(builder, "my-secret", mock(Retryer.class), 9);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("mutually exclusive"));
        }
        verify(builder, never()).retryer(any(Retryer.class));
    }

    @Test
    public void syncBuilderRejectsSingleAttemptBudget() throws Exception {
        stubSecret();
        OSSClientBuilder builder = syncBuilder(mock(OSSClient.class));

        try {
            new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                    .getOssV2Client(builder, "my-secret", null, 1);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("at least 2"));
        }
        verify(builder, never()).retryer(any(Retryer.class));
    }

    @Test
    public void syncBuilderRejectsUserRetryerWithSingleAttempt() throws Exception {
        stubSecret();
        OSSClientBuilder builder = syncBuilder(mock(OSSClient.class));
        Retryer userRetryer = mock(Retryer.class);
        when(userRetryer.maxAttempts()).thenReturn(1);

        try {
            new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                    .getOssV2Client(builder, "my-secret", userRetryer, null);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("at least 2"));
        }
        verify(builder, never()).retryer(any(Retryer.class));
    }

    @Test
    public void syncUpdaterRegisteredWithProxyIdentityAndInnerCloseTarget() throws Exception {
        stubSecret();
        OSSClient inner = mock(OSSClient.class);
        OSSClientBuilder builder = syncBuilder(inner);

        OSSClient proxy = new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2Client(builder, "my-secret");

        ArgumentCaptor<SecretsManagerPluginCredentialUpdater> captor =
                ArgumentCaptor.forClass(SecretsManagerPluginCredentialUpdater.class);
        verify(mockSecretsManagerPlugin).registerSecretsManagerPluginUpdater(
                eq("real-secret"), captor.capture());

        OssV2PluginCredentialUpdater<?> updater =
                (OssV2PluginCredentialUpdater<?>) captor.getValue();
        assertSame(proxy, updater.getClient());
        updater.close();
        verify(inner).close();
    }

    @Test
    public void syncUpdaterUsesExchangeNameNotSecretInfoName() throws Exception {
        when(mockSecretsManagerPlugin.getSecretName(anyString())).thenReturn("exchanged-name");
        SecretInfo secretInfo = new SecretInfo();
        secretInfo.setSecretName("service-returned-name");
        secretInfo.setSecretValue("{\"AccessKeyId\":\"ak\",\"AccessKeySecret\":\"sk\"}");
        when(mockSecretsManagerPlugin.getSecretInfo("exchanged-name")).thenReturn(secretInfo);
        OSSClientBuilder builder = syncBuilder(mock(OSSClient.class));

        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin);
        OSSClient proxy = plugin.getOssV2Client(builder, "my-secret");
        plugin.closeOssV2Client(proxy, "my-secret");

        verify(mockSecretsManagerPlugin).registerSecretsManagerPluginUpdater(
                eq("exchanged-name"), any(SecretsManagerPluginCredentialUpdater.class));
        verify(mockSecretsManagerPlugin).closeSecretsManagerPluginUpdaterAndClient(
                eq("exchanged-name"), same(proxy));
    }

    @Test
    public void asyncBuilderNullRejected() throws Exception {
        try {
            new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                    .getOssV2AsyncClient((OSSAsyncClientBuilder) null, "my-secret", null, null);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertEquals("Missing parameter builder", e.getMessage());
        }
    }

    @Test
    public void asyncBuilderTwoArg() throws Exception {
        stubSecret();
        OSSAsyncClientBuilder builder = asyncBuilder(mock(OSSAsyncClient.class));

        OSSAsyncClient proxy = new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2AsyncClient(builder, "my-secret");

        assertNotNull(proxy);
        ArgumentCaptor<Retryer> captor = ArgumentCaptor.forClass(Retryer.class);
        verify(builder).retryer(captor.capture());
        assertTrue(captor.getValue() instanceof OssV2PluginRetryer);
    }

    /**
     * {@link #syncBuilderThreeArgHandlerOnlyComposesLikeFiveArg()} 的异步对应项：
     * 仅接收 handler 的重载，正是
     * {@code SecretsManagerOssV2PluginManager.getOssV2AsyncClient(builder, secretName, handler)}
     * 委托的方法。
     */
    @Test
    public void asyncBuilderThreeArgHandlerOnlyComposesLikeFiveArg() throws Exception {
        stubSecret();
        OSSAsyncClientBuilder builder = asyncBuilder(mock(OSSAsyncClient.class));
        AKExpireHandler<Exception> handler = mock(AKExpireHandler.class);
        when(handler.judgeAKExpire(any(Exception.class))).thenReturn(false);

        assertNotNull(new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2AsyncClient(builder, "my-secret", handler));

        ArgumentCaptor<Retryer> captor = ArgumentCaptor.forClass(Retryer.class);
        verify(builder).retryer(captor.capture());
        assertTrue(captor.getValue() instanceof OssV2PluginRetryer);
        assertEquals(3, captor.getValue().maxAttempts());
        Exception error = new RuntimeException("boom");
        captor.getValue().isErrorRetryable(error);
        verify(handler).judgeAKExpire(error);
    }

    @Test
    public void asyncBuilderFourArgWithUserRetryer() throws Exception {
        stubSecret();
        OSSAsyncClientBuilder builder = asyncBuilder(mock(OSSAsyncClient.class));
        Retryer userRetryer = mock(Retryer.class);
        when(userRetryer.maxAttempts()).thenReturn(2);

        new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2AsyncClient(builder, "my-secret", userRetryer, null);

        ArgumentCaptor<Retryer> captor = ArgumentCaptor.forClass(Retryer.class);
        verify(builder).retryer(captor.capture());
        assertTrue(captor.getValue() instanceof OssV2PluginRetryer);
        verify(mockSecretsManagerPlugin).registerSecretsManagerPluginUpdater(
                eq("real-secret"), any(SecretsManagerPluginCredentialUpdater.class));
    }

    @Test
    public void asyncBuilderRejectsRetryerWithMaxAttempts() throws Exception {
        stubSecret();
        OSSAsyncClientBuilder builder = asyncBuilder(mock(OSSAsyncClient.class));

        try {
            new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                    .getOssV2AsyncClient(builder, "my-secret", mock(Retryer.class), 5);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("mutually exclusive"));
        }
        verify(builder, never()).retryer(any(Retryer.class));
    }

    @Test
    public void dualBuilderNullRejected() throws Exception {
        try {
            new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                    .getOssV2DualClient((OSSDualClientBuilder) null, "my-secret", null, null,
                            null);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertEquals("Missing parameter builder", e.getMessage());
        }
    }

    @Test
    public void dualBuilderUsesCustomAkExpireHandler() throws Exception {
        stubSecret();
        OSSDualClientBuilder builder = dualBuilder(mock(OSSDualClient.class));
        AKExpireHandler<Exception> handler = mock(AKExpireHandler.class);
        when(handler.judgeAKExpire(any(Exception.class))).thenReturn(false);

        new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2DualClient(builder, "my-secret", null, null, handler);

        ArgumentCaptor<Retryer> captor = ArgumentCaptor.forClass(Retryer.class);
        verify(builder).retryer(captor.capture());
        Exception error = new RuntimeException("boom");
        captor.getValue().isErrorRetryable(error);
        verify(handler).judgeAKExpire(error);
    }

    @Test
    public void closeOssV2ClientDelegates() throws IOException {
        when(mockSecretsManagerPlugin.getSecretName("my-secret")).thenReturn("real-secret");
        OSSClient client = mock(OSSClient.class);

        new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .closeOssV2Client(client, "my-secret");

        verify(mockSecretsManagerPlugin)
                .closeSecretsManagerPluginUpdaterAndClient("real-secret", client);
    }

    @Test
    public void closeOssV2AsyncClientDelegates() throws IOException {
        when(mockSecretsManagerPlugin.getSecretName("my-secret")).thenReturn("real-secret");
        OSSAsyncClient client = mock(OSSAsyncClient.class);

        new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .closeOssV2AsyncClient(client, "my-secret");

        verify(mockSecretsManagerPlugin)
                .closeSecretsManagerPluginUpdaterAndClient("real-secret", client);
    }

    @Test
    public void destroyClosesRegisteredUpdaterTypes() throws IOException {
        new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin).destroy();

        verify(mockSecretsManagerPlugin).closeSecretsManagerPluginUpdaterAndClient(
                argThat(set -> set != null && set.contains(OssV2PluginCredentialUpdater.class)));
    }

    @Test
    public void proxyCloseHookDeregistersWithProxyIdentity() throws Exception {
        stubSecret();
        OSSClientBuilder builder = syncBuilder(mock(OSSClient.class));

        OSSClient proxy = new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2Client(builder, "my-secret");
        proxy.close();

        verify(mockSecretsManagerPlugin)
                .closeSecretsManagerPluginUpdaterAndClient(eq("real-secret"), same(proxy));
    }

    @Test
    public void proxyNonCloseMethodDelegatesToInnerClient() throws Exception {
        stubSecret();
        OSSClient inner = mock(OSSClient.class);
        when(inner.toString()).thenReturn("inner");
        OSSClientBuilder builder = syncBuilder(inner);

        OSSClient proxy = new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin)
                .getOssV2Client(builder, "my-secret");

        assertEquals("inner", proxy.toString());
        verify(mockSecretsManagerPlugin, never())
                .closeSecretsManagerPluginUpdaterAndClient(anyString(), any());
    }

}