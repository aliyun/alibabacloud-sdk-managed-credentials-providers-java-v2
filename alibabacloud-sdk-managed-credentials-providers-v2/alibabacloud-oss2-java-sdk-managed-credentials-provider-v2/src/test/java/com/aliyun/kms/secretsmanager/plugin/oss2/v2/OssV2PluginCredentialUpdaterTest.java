package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.OssV2PluginCredentialUpdater;
import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.OssV2PluginCredentialsProvider;
import com.aliyun.kms.secretsmanager.plugin.v2.common.auth.SecretsManagerPluginCredentials;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.CredentialsUtils;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.credentials.Credentials;
import com.aliyuncs.kms.secretsmanager.client.v2.model.SecretInfo;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import java.io.IOException;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * {@link OssV2PluginCredentialUpdater} 的单元测试。
 *
 * <p>在 JDK 19 及以上运行需追加 JVM 参数 {@code -Dnet.bytebuddy.experimental=true}：
 * 本模块依赖 mockito-inline 3.12.4，其 byte-buddy 1.11.13 内嵌 ASM 仅支持到类文件
 * major 版本 62（Java 18）；mock 类型层级包含 JDK 19+ 编译的类时 mock 创建失败。</p>
 */
public class OssV2PluginCredentialUpdaterTest {

    private OSSClient mockOssClient;
    private OssV2PluginCredentialsProvider mockProvider;
    private OssV2PluginCredentialUpdater updater;

    @Before
    public void setUp() {
        mockOssClient = mock(OSSClient.class);
        mockProvider = mock(OssV2PluginCredentialsProvider.class);
        updater = new OssV2PluginCredentialUpdater(mockOssClient, mockProvider);
    }

    @Test
    public void testGetClient() {
        assertSame(mockOssClient, updater.getClient());
    }

    @Test
    public void testUpdateCredential() {
        SecretInfo secretInfo = new SecretInfo();
        secretInfo.setSecretValue("{\"AccessKeyId\":\"test-ak\",\"AccessKeySecret\":\"test-sk\"}");

        SecretsManagerPluginCredentials pluginCreds = mock(SecretsManagerPluginCredentials.class);
        when(pluginCreds.getAccessKeyId()).thenReturn("test-ak");
        when(pluginCreds.getAccessKeySecret()).thenReturn("test-sk");

        try (MockedStatic<CredentialsUtils> mockedUtils = mockStatic(CredentialsUtils.class)) {
            mockedUtils.when(() -> CredentialsUtils.generateCredentialsBySecret(secretInfo.getSecretValue()))
                    .thenReturn(pluginCreds);

            updater.updateCredential(secretInfo);

            verify(mockProvider).setCredentials(argThat(creds ->
                    "test-ak".equals(creds.accessKeyId()) &&
                    "test-sk".equals(creds.accessKeySecret())
            ));
        }
    }

    @Test
    public void testClose() throws Exception {
        updater.close();
        verify(mockOssClient).close();
    }

    /**
     * {@code close} 失败不会被吞掉：底层异常被包装成 {@link IOException} 后重新抛出，
     * 因此已关闭的客户端仍会暴露失败。
     * （此测试原名 {@code testCloseDoesNotThrowWhenAlreadyClosed}，该名称断言的行为与
     * 测试实际验证的行为相反。）
     */
    @Test
    public void testCloseWrapsUnderlyingFailureInIOException() throws Exception {
        doThrow(new Exception("already closed")).when(mockOssClient).close();
        try {
            updater.close();
            fail("Expected IOException");
        } catch (IOException e) {
            assertEquals("java.lang.Exception: already closed", e.getMessage());
        }
        verify(mockOssClient).close();
    }

    @Test
    public void testThreeArgConstructorClosesTargetNotIdentity() throws Exception {
        Object identity = new Object();
        AutoCloseable closeTarget = mock(AutoCloseable.class);

        OssV2PluginCredentialUpdater<Object> separated =
                new OssV2PluginCredentialUpdater<Object>(identity, closeTarget, mockProvider);

        assertSame(identity, separated.getClient());
        separated.close();
        verify(closeTarget).close();
    }

    @Test
    public void testNullCloseTargetIsNoOp() throws Exception {
        OssV2PluginCredentialUpdater<String> separated =
                new OssV2PluginCredentialUpdater<String>("identity", null, mockProvider);

        assertEquals("identity", separated.getClient());
        separated.close();
    }
}