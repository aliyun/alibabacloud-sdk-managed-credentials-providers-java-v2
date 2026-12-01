package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.ProxyOSSV2AsyncClient.ProxyOSSV2AsyncClientBuilder;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AKExpireHandler;
import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.OSSAsyncClientBuilder;
import com.aliyun.sdk.service.oss2.credentials.CredentialsProvider;
import com.aliyun.sdk.service.oss2.retry.Retryer;
import com.aliyun.sdk.service.oss2.signer.Signer;
import com.aliyun.sdk.service.oss2.transport.HttpClient;
import com.aliyuncs.kms.secretsmanager.client.v2.exception.CacheSecretException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * {@link ProxyOSSV2AsyncClientBuilder} 的单元测试：构建参数、懒初始化与全部转发方法。
 *
 * <p>在 JDK 19 及以上运行需追加 JVM 参数 {@code -Dnet.bytebuddy.experimental=true}：
 * 本模块依赖 mockito-inline 3.12.4，其 byte-buddy 1.11.13 内嵌 ASM 仅支持到类文件
 * major 版本 62（Java 18）；mock 类型层级包含 JDK 19+ 编译的类时 mock 创建失败。</p>
 */
public class ProxyOSSV2AsyncClientBuilderTest {

    private ProxyOSSV2AsyncClientBuilder builder;
    private OSSAsyncClientBuilder delegate;
    private MockedStatic<OSSAsyncClient> mockedOssAsyncClient;
    private MockedStatic<SecretsManagerOssV2PluginManager> mockedManager;

    @Before
    public void setUp() {
        builder = ProxyOSSV2AsyncClient.newBuilder();
        delegate = mock(OSSAsyncClientBuilder.class);
        mockedOssAsyncClient = mockStatic(OSSAsyncClient.class);
        mockedOssAsyncClient.when(OSSAsyncClient::newBuilder).thenReturn(delegate);
        mockedManager = mockStatic(SecretsManagerOssV2PluginManager.class);
    }

    @After
    public void tearDown() {
        mockedManager.close();
        mockedOssAsyncClient.close();
    }

    @Test
    public void buildWithoutSecretNameThrows() {
        try {
            builder.build();
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertEquals("Missing parameter secretName", e.getMessage());
        }
        verifyNoInteractions(delegate);
    }

    @Test
    public void buildWithEmptySecretNameThrows() {
        builder.secretName("");
        try {
            builder.build();
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertEquals("Missing parameter secretName", e.getMessage());
        }
    }

    @Test
    public void buildHappyPathPassesBuilderSecretRetryerAndAttempts() throws Exception {
        OSSAsyncClient client = mock(OSSAsyncClient.class);
        Retryer retryer = mock(Retryer.class);
        mockedManager.when(() -> SecretsManagerOssV2PluginManager.getOssV2AsyncClient(
                delegate, "my-secret", retryer, 5, null)).thenReturn(client);

        OSSAsyncClient result = builder.secretName("my-secret").retryer(retryer)
                .retryMaxAttempts(5).build();

        assertSame(client, result);
        mockedManager.verify(() -> SecretsManagerOssV2PluginManager.getOssV2AsyncClient(
                delegate, "my-secret", retryer, 5, null));
    }

    @Test
    public void buildForwardsCustomAkExpireHandler() throws Exception {
        OSSAsyncClient client = mock(OSSAsyncClient.class);
        @SuppressWarnings("unchecked")
        AKExpireHandler<Exception> handler = mock(AKExpireHandler.class);
        mockedManager.when(() -> SecretsManagerOssV2PluginManager.getOssV2AsyncClient(
                delegate, "my-secret", null, null, handler)).thenReturn(client);

        assertSame(client, builder.secretName("my-secret").akExpireHandler(handler).build());
        mockedManager.verify(() -> SecretsManagerOssV2PluginManager.getOssV2AsyncClient(
                delegate, "my-secret", null, null, handler));
    }

    @Test
    public void buildWithoutRetryerPassesNulls() throws Exception {
        OSSAsyncClient client = mock(OSSAsyncClient.class);
        mockedManager.when(() -> SecretsManagerOssV2PluginManager.getOssV2AsyncClient(
                delegate, "my-secret", null, null, null)).thenReturn(client);

        assertSame(client, builder.secretName("my-secret").build());
    }

    @Test
    public void buildWrapsCacheSecretException() throws Exception {
        mockedManager.when(() -> SecretsManagerOssV2PluginManager.getOssV2AsyncClient(
                delegate, "my-secret", null, null, null))
                .thenThrow(new CacheSecretException("secret not found"));

        try {
            builder.secretName("my-secret").build();
            fail("expected RuntimeException");
        } catch (RuntimeException e) {
            assertTrue(e.getCause() instanceof CacheSecretException);
            assertEquals("secret not found", e.getCause().getMessage());
        }
    }

    @Test
    public void credentialsProviderRejected() {
        try {
            builder.credentialsProvider(mock(CredentialsProvider.class));
            fail("expected UnsupportedOperationException");
        } catch (UnsupportedOperationException e) {
            assertTrue(e.getMessage().contains("secretName"));
        }
    }

    @Test
    public void delegateCreatedLazily() {
        mockedOssAsyncClient.verify(OSSAsyncClient::newBuilder, never());

        assertSame(builder, builder.region("cn-hangzhou"));
        mockedOssAsyncClient.verify(OSSAsyncClient::newBuilder, times(1));

        assertSame(builder, builder.endpoint("oss-cn-hangzhou.aliyuncs.com"));
        mockedOssAsyncClient.verify(OSSAsyncClient::newBuilder, times(1));
    }

    @Test
    public void retryerStoredNotForwarded() throws Exception {
        Retryer retryer = mock(Retryer.class);
        assertSame(builder, builder.retryer(retryer));
        verify(delegate, never()).retryer(any(Retryer.class));

        OSSAsyncClient client = mock(OSSAsyncClient.class);
        mockedManager.when(() -> SecretsManagerOssV2PluginManager.getOssV2AsyncClient(
                delegate, "my-secret", retryer, null, null)).thenReturn(client);
        assertSame(client, builder.secretName("my-secret").build());
    }

    @Test
    public void retryMaxAttemptsStoredAndForwarded() throws Exception {
        assertSame(builder, builder.retryMaxAttempts(7));
        verify(delegate).retryMaxAttempts(7);

        OSSAsyncClient client = mock(OSSAsyncClient.class);
        mockedManager.when(() -> SecretsManagerOssV2PluginManager.getOssV2AsyncClient(
                delegate, "my-secret", null, 7, null)).thenReturn(client);
        assertSame(client, builder.secretName("my-secret").build());
    }

    @Test
    public void forwardRegion() {
        assertSame(builder, builder.region("cn-hangzhou"));
        verify(delegate).region("cn-hangzhou");
    }

    @Test
    public void forwardEndpoint() {
        assertSame(builder, builder.endpoint("oss-cn-hangzhou.aliyuncs.com"));
        verify(delegate).endpoint("oss-cn-hangzhou.aliyuncs.com");
    }

    @Test
    public void forwardSigner() {
        Signer signer = mock(Signer.class);
        assertSame(builder, builder.signer(signer));
        verify(delegate).signer(signer);
    }

    @Test
    public void forwardSignatureVersion() {
        assertSame(builder, builder.signatureVersion("v4"));
        verify(delegate).signatureVersion("v4");
    }

    @Test
    public void forwardDisableSsl() {
        assertSame(builder, builder.disableSsl(Boolean.TRUE));
        verify(delegate).disableSsl(Boolean.TRUE);
    }

    @Test
    public void forwardUseDualStackEndpoint() {
        assertSame(builder, builder.useDualStackEndpoint(Boolean.TRUE));
        verify(delegate).useDualStackEndpoint(Boolean.TRUE);
    }

    @Test
    public void forwardUseInternalEndpoint() {
        assertSame(builder, builder.useInternalEndpoint(Boolean.TRUE));
        verify(delegate).useInternalEndpoint(Boolean.TRUE);
    }

    @Test
    public void forwardUseAccelerateEndpoint() {
        assertSame(builder, builder.useAccelerateEndpoint(Boolean.TRUE));
        verify(delegate).useAccelerateEndpoint(Boolean.TRUE);
    }

    @Test
    public void forwardUseCName() {
        assertSame(builder, builder.useCName(Boolean.TRUE));
        verify(delegate).useCName(Boolean.TRUE);
    }

    @Test
    public void forwardUsePathStyle() {
        assertSame(builder, builder.usePathStyle(Boolean.TRUE));
        verify(delegate).usePathStyle(Boolean.TRUE);
    }

    @Test
    public void forwardUseVirtualHostedAlias() {
        assertSame(builder, builder.useVirtualHostedAlias(Boolean.TRUE));
        verify(delegate).useVirtualHostedAlias(Boolean.TRUE);
    }

    @Test
    public void forwardHttpClient() {
        HttpClient httpClient = mock(HttpClient.class);
        assertSame(builder, builder.httpClient(httpClient));
        verify(delegate).httpClient(httpClient);
    }

    @Test
    public void forwardAdditionalHeaders() {
        List<String> headers = Collections.singletonList("x-test");
        assertSame(builder, builder.additionalHeaders(headers));
        verify(delegate).additionalHeaders(headers);
    }

    @Test
    public void forwardDefaultRequestHeaders() {
        Map<String, String> headers = Collections.singletonMap("x-test", "1");
        assertSame(builder, builder.defaultRequestHeaders(headers));
        verify(delegate).defaultRequestHeaders(headers);
    }

    @Test
    public void forwardUserAgent() {
        assertSame(builder, builder.userAgent("app/1.0"));
        verify(delegate).userAgent("app/1.0");
    }

    @Test
    public void forwardConnectTimeout() {
        Duration timeout = Duration.ofSeconds(3);
        assertSame(builder, builder.connectTimeout(timeout));
        verify(delegate).connectTimeout(timeout);
    }

    @Test
    public void forwardReadWriteTimeout() {
        Duration timeout = Duration.ofSeconds(4);
        assertSame(builder, builder.readWriteTimeout(timeout));
        verify(delegate).readWriteTimeout(timeout);
    }

    @Test
    public void forwardInsecureSkipVerify() {
        assertSame(builder, builder.insecureSkipVerify(true));
        verify(delegate).insecureSkipVerify(true);
    }

    @Test
    public void forwardEnabledRedirect() {
        assertSame(builder, builder.enabledRedirect(true));
        verify(delegate).enabledRedirect(true);
    }

    @Test
    public void forwardProxyHost() {
        assertSame(builder, builder.proxyHost("127.0.0.1:8080"));
        verify(delegate).proxyHost("127.0.0.1:8080");
    }

    @Test
    public void forwardProxyFromEnvironment() {
        assertSame(builder, builder.proxyFromEnvironment(true));
        verify(delegate).proxyFromEnvironment(true);
    }

    @Test
    public void forwardDisableUploadCRC64Check() {
        assertSame(builder, builder.disableUploadCRC64Check(true));
        verify(delegate).disableUploadCRC64Check(true);
    }

    @Test
    public void forwardAccountId() {
        assertSame(builder, builder.accountId("123456"));
        verify(delegate).accountId("123456");
    }

    @Test
    public void forwardScheduledExecutorService() {
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        assertSame(builder, builder.scheduledExecutorService(executor));
        verify(delegate).scheduledExecutorService(executor);
    }
}