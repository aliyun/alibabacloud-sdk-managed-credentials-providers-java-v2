package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.OssV2PluginRetryer;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AKExpireHandler;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPlugin;
import com.aliyun.sdk.service.oss2.exceptions.OperationException;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.retry.Retryer;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.Logger;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * {@link OssV2PluginRetryer} 的单元测试：AK 过期时向插件请求异步刷新、重试判定与退避阶梯。
 *
 * <p>在 JDK 19 及以上运行需追加 JVM 参数 {@code -Dnet.bytebuddy.experimental=true}：
 * 本模块依赖 mockito-inline 3.12.4，其 byte-buddy 1.11.13 内嵌 ASM 仅支持到类文件
 * major 版本 62（Java 18）；mock 类型层级包含 JDK 19+ 编译的类时 mock 创建失败。</p>
 */
public class OssV2PluginRetryerTest {

    private static final String SECRET_NAME = "real-my-secret";

    private Retryer delegate;
    private AliyunSDKSecretsManagerPlugin secretsManagerPlugin;

    @Before
    public void setUp() {
        delegate = mock(Retryer.class);
        secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
    }

    private static Exception akExpireError() {
        Map<String, String> errorFields = new HashMap<String, String>();
        errorFields.put("Code", "InvalidAccessKeyId");
        ServiceException se = ServiceException.newBuilder()
                .statusCode(403)
                .errorFields(errorFields)
                .build();
        return new OperationException("PutObject", se);
    }

    private static Exception nonAkError() {
        Map<String, String> errorFields = new HashMap<String, String>();
        errorFields.put("Code", "AccessDenied");
        ServiceException se = ServiceException.newBuilder()
                .statusCode(403)
                .errorFields(errorFields)
                .build();
        return new OperationException("PutObject", se);
    }

    private OssV2PluginRetryer retryer() {
        return new OssV2PluginRetryer(delegate, secretsManagerPlugin, SECRET_NAME,
                new OssV2PluginAKExpireHandler());
    }

    private OssV2PluginRetryer retryer(AKExpireHandler<Exception> handler) {
        return new OssV2PluginRetryer(delegate, secretsManagerPlugin, SECRET_NAME, handler);
    }

    @Test
    public void akExpireRetryableWhenThePluginReportsARefresh() {
        when(secretsManagerPlugin.refreshSecretInfoAsync(SECRET_NAME)).thenReturn(true);

        assertTrue(retryer().isErrorRetryable(akExpireError()));
        verify(secretsManagerPlugin).refreshSecretInfoAsync(SECRET_NAME);
    }

    @Test
    public void akExpireRetryableEvictsIdleConnections() {
        when(secretsManagerPlugin.refreshSecretInfoAsync(SECRET_NAME)).thenReturn(true);
        int[] evictions = {0};
        OssV2PluginRetryer retryer = retryer();
        retryer.setIdleConnectionEvictor(() -> evictions[0]++);

        assertTrue(retryer.isErrorRetryable(akExpireError()));
        assertEquals(1, evictions[0]);
    }

    @Test
    public void akExpireNotRetryableDoesNotEvictIdleConnections() {
        when(secretsManagerPlugin.refreshSecretInfoAsync(SECRET_NAME)).thenReturn(false);
        OssV2PluginRetryer retryer = retryer();
        retryer.setIdleConnectionEvictor(() -> {
            throw new AssertionError("must not evict when the plugin rejects the retry");
        });

        assertFalse(retryer.isErrorRetryable(akExpireError()));
    }

    @Test
    public void evictorFailureDoesNotBlockTheRetry() {
        List<String> warnings = new ArrayList<String>();
        CommonLoggerTestSupport.register(mock(Logger.class, recordingAnswer(warnings)));
        try {
            when(secretsManagerPlugin.refreshSecretInfoAsync(SECRET_NAME)).thenReturn(true);
            OssV2PluginRetryer retryer = retryer();
            retryer.setIdleConnectionEvictor(() -> {
                throw new IllegalStateException("pool already closed");
            });

            assertTrue(retryer.isErrorRetryable(akExpireError()));
            assertEquals("a failed eviction must be visible in the log", 1,
                    countWarningsStartingWith(warnings, "Failed to close idle OSS connections"));
        } finally {
            CommonLoggerTestSupport.register();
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

    private static long countWarningsStartingWith(List<String> warnings, String prefix) {
        long count = 0;
        for (String warning : warnings) {
            if (warning != null && warning.startsWith(prefix)) {
                count++;
            }
        }
        return count;
    }

    @Test
    public void everyAkExpireAsksThePluginNoLocalDedupe() {
        when(secretsManagerPlugin.refreshSecretInfoAsync(SECRET_NAME)).thenReturn(true);
        OssV2PluginRetryer retryer = retryer();

        assertTrue(retryer.isErrorRetryable(akExpireError()));
        assertTrue(retryer.isErrorRetryable(akExpireError()));

        verify(secretsManagerPlugin, times(2)).refreshSecretInfoAsync(SECRET_NAME);
    }

    @Test
    public void nonAkExceptionDelegatesTrue() {
        when(delegate.isErrorRetryable(any(Throwable.class))).thenReturn(true);

        assertTrue(retryer().isErrorRetryable(nonAkError()));
        verify(delegate).isErrorRetryable(any(Throwable.class));
        verify(secretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
    }

    @Test
    public void nonAkExceptionDelegatesFalse() {
        when(delegate.isErrorRetryable(any(Throwable.class))).thenReturn(false);

        assertFalse(retryer().isErrorRetryable(nonAkError()));
        verify(delegate).isErrorRetryable(any(Throwable.class));
    }

    @Test
    public void nonExceptionErrorDelegates() {
        AssertionError error = new AssertionError("boom");
        when(delegate.isErrorRetryable(error)).thenReturn(true);

        assertTrue(retryer().isErrorRetryable(error));
        verify(delegate).isErrorRetryable(error);
    }

    private static Exception customError() {
        Map<String, String> errorFields = new HashMap<String, String>();
        errorFields.put("Code", "CustomExpired");
        ServiceException se = ServiceException.newBuilder()
                .statusCode(400)
                .errorFields(errorFields)
                .build();
        return new OperationException("PutObject", se);
    }

    @Test
    public void customHandlerRecognisesCustomCodeAndRetries() {
        when(secretsManagerPlugin.refreshSecretInfoAsync(SECRET_NAME)).thenReturn(true);
        AKExpireHandler<Exception> handler = new AKExpireHandler<Exception>() {
            @Override
            public boolean judgeAKExpire(Exception e) {
                return "CustomExpired".equals(
                        OssV2PluginAKExpireHandler.findServiceException(e).errorCode());
            }
        };

        assertTrue(retryer(handler).isErrorRetryable(customError()));
        verify(secretsManagerPlugin).refreshSecretInfoAsync(SECRET_NAME);
        verify(delegate, never()).isErrorRetryable(any(Throwable.class));
    }

    @Test
    public void customHandlerRejectingDefaultCodeFallsBackToDelegate() {
        when(delegate.isErrorRetryable(any(Throwable.class))).thenReturn(true);
        AKExpireHandler<Exception> handler = new AKExpireHandler<Exception>() {
            @Override
            public boolean judgeAKExpire(Exception e) {
                return false;
            }
        };

        assertTrue(retryer(handler).isErrorRetryable(akExpireError()));
        verify(secretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
        verify(delegate).isErrorRetryable(any(Throwable.class));
    }

    @Test
    public void customHandlerNeverSeesNonExceptionError() {
        AssertionError error = new AssertionError("boom");
        when(delegate.isErrorRetryable(error)).thenReturn(true);
        AKExpireHandler<Exception> handler = mock(AKExpireHandler.class);

        assertTrue(retryer(handler).isErrorRetryable(error));
        verifyNoInteractions(handler);
        verify(delegate).isErrorRetryable(error);
    }

    @Test
    public void nullCustomHandlerUsesDefault() {
        assertFalse(retryer(null).isErrorRetryable(akExpireError()));
    }

    @Test
    public void maxAttemptsDelegates() {
        when(delegate.maxAttempts()).thenReturn(7);
        assertEquals(7, retryer().maxAttempts());
    }

    @Test
    public void retryDelayDelegatesForNonAkError() {
        Duration delay = Duration.ofMillis(250);
        Exception error = new RuntimeException("x");
        when(delegate.retryDelay(2, error)).thenReturn(delay);

        assertSame(delay, retryer().retryDelay(2, error));
        verify(delegate).retryDelay(2, error);
    }

    @Test
    public void akExpireRetryDelayBacksOffLinearly() {
        OssV2PluginRetryer retryer = retryer();

        assertEquals(Duration.ofMillis(300), retryer.retryDelay(1, akExpireError()));
        assertEquals(Duration.ofMillis(600), retryer.retryDelay(2, akExpireError()));
        assertEquals(Duration.ofMillis(900), retryer.retryDelay(3, akExpireError()));
        verify(delegate, never()).retryDelay(anyInt(), any(Throwable.class));
    }

    @Test
    public void akExpireRetryDelayIsCapped() {
        assertEquals(Duration.ofMillis(1_500), retryer().retryDelay(6, akExpireError()));
    }

    @Test
    public void akExpireRetryDelayClampsNonPositiveAttemptCount() {
        assertEquals(Duration.ofMillis(300), retryer().retryDelay(0, akExpireError()));
    }

    @Test
    public void customHandlerControlsTheRetryDelayClassification() {
        AKExpireHandler<Exception> handler = new AKExpireHandler<Exception>() {
            @Override
            public boolean judgeAKExpire(Exception e) {
                return "CustomExpired".equals(
                        OssV2PluginAKExpireHandler.findServiceException(e).errorCode());
            }
        };

        assertEquals(Duration.ofMillis(300), retryer(handler).retryDelay(1, customError()));
    }
}