package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.FileChannelReplayableInputStream;
import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.SecretsManagerOssV2Plugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPlugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.auth.SecretsManagerPluginCredentials;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.CredentialsUtils;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.aliyun.sdk.service.oss2.OperationOptions;
import com.aliyun.sdk.service.oss2.credentials.CredentialsProvider;
import com.aliyun.sdk.service.oss2.exceptions.OperationException;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.PresignResult;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectResult;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import com.aliyuncs.kms.secretsmanager.client.v2.model.SecretInfo;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * 代理层的流处理：文件型请求体包装为 {@link FileChannelReplayableInputStream}，
 * 使 SDK 中间件在 AK 过期重试后能够重放；非文件请求体保持原样。当 AK 过期错误仍然
 * 到达代理（中间件已放弃，或请求体不可重放）时，代理刷新凭据使后续调用恢复，
 * 并与重试器自身的刷新去重。
 *
 * <p>在 JDK 19 及以上运行需追加 JVM 参数 {@code -Dnet.bytebuddy.experimental=true}：
 * 本模块依赖 mockito-inline 3.12.4，其 byte-buddy 1.11.13 内嵌 ASM 仅支持到类文件
 * major 版本 62（Java 18）；mock 类型层级包含 JDK 19+ 编译的类时 mock 创建失败。</p>
 */
public class OssV2StreamReplayTest {

    private static final byte[] CONTENT = "stream replay content 0123456789".getBytes(StandardCharsets.UTF_8);

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private AliyunSDKSecretsManagerPlugin mockSecretsManagerPlugin;
    private OSSClient mockInnerClient;

    @BeforeClass
    public static void registerPluginLogger() {
        CommonLoggerTestSupport.register();
    }

    @Before
    public void setUp() {
        mockSecretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        mockInnerClient = mock(OSSClient.class);
    }

    /** 围绕 {@link #mockInnerClient} 构建真实的插件代理。 */
    private OSSClient buildProxy() throws Exception {
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(mockSecretsManagerPlugin);
        when(mockSecretsManagerPlugin.getSecretName("my-secret")).thenReturn("real-my-secret");

        SecretInfo secretInfo = new SecretInfo();
        secretInfo.setSecretName("real-my-secret");
        secretInfo.setSecretValue("{\"AccessKeyId\":\"ak\",\"AccessKeySecret\":\"sk\"}");
        when(mockSecretsManagerPlugin.getSecretInfo("real-my-secret")).thenReturn(secretInfo);

        SecretsManagerPluginCredentials pluginCreds = mock(SecretsManagerPluginCredentials.class);
        when(pluginCreds.getAccessKeyId()).thenReturn("ak");
        when(pluginCreds.getAccessKeySecret()).thenReturn("sk");

        try (MockedStatic<CredentialsUtils> mockedUtils = mockStatic(CredentialsUtils.class);
             MockedStatic<OSSClient> mockedOssClient = mockStatic(OSSClient.class)) {

            mockedUtils.when(() -> CredentialsUtils.generateCredentialsBySecret(secretInfo.getSecretValue()))
                    .thenReturn(pluginCreds);

            OSSClientBuilder mockBuilder = mock(OSSClientBuilder.class);
            when(mockBuilder.credentialsProvider(any(CredentialsProvider.class))).thenReturn(mockBuilder);
            when(mockBuilder.region(anyString())).thenReturn(mockBuilder);
            when(mockBuilder.build()).thenReturn(mockInnerClient);
            mockedOssClient.when(OSSClient::newBuilder).thenReturn(mockBuilder);

            return plugin.getOssV2Client(mockBuilder, "my-secret");
        }
    }

    private static OperationException invalidAccessKeyId() {
        Map<String, String> errorFields = new HashMap<>();
        errorFields.put("Code", "InvalidAccessKeyId");
        errorFields.put("Message", "The OSS Access Key Id you provided does not exist");
        ServiceException se = ServiceException.newBuilder()
                .statusCode(403)
                .errorFields(errorFields)
                .build();
        return new OperationException("PutObject", se);
    }

    private static byte[] drain(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private File contentFile() throws IOException {
        File f = tmp.newFile("body.bin");
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(CONTENT);
        }
        return f;
    }

    private static PutObjectRequest fileRequest(File file) {
        return PutObjectRequest.newBuilder()
                .bucket("verify-bucket-oss2-test").key("k")
                .body(BinaryData.fromStream(newFileStream(file), file.length()))
                .build();
    }

    private static FileInputStream newFileStream(File file) {
        try {
            return new FileInputStream(file);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * 刻意不支持 mark/reset 的 {@link InputStream}，代表无法重放的网络/管道流。
     */
    private static final class NonReplayableStream extends InputStream {
        private final InputStream delegate;

        NonReplayableStream(byte[] data) {
            this.delegate = new ByteArrayInputStream(data);
        }

        @Override
        public boolean markSupported() {
            return false;
        }

        @Override
        public int read() throws IOException {
            return delegate.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return delegate.read(b, off, len);
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }

    @Test
    public void fileBodyIsWrappedAsReplayableAndClosedAfterOperation() throws Exception {
        OSSClient proxy = buildProxy();
        File f = contentFile();

        ArgumentCaptor<PutObjectRequest> captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        PutObjectResult ok = PutObjectResult.newBuilder().build();
        when(mockInnerClient.putObject(captor.capture())).thenAnswer(inv -> {
            PutObjectRequest req = inv.getArgument(0);
            assertEquals("file body must be wrapped as replayable",
                    true, req.body().isReplayable());
            InputStream first = req.body().toStream();
            assertArrayEquals(CONTENT, drain(first));
            first.close();
            assertArrayEquals("wrapper must replay after transport close",
                    CONTENT, drain(req.body().toStream()));
            return ok;
        });

        PutObjectRequest request = fileRequest(f);
        assertSame(ok, proxy.putObject(request));

        assertFalse(request.body().isReplayable());
        PutObjectRequest sent = captor.getValue();
        try {
            sent.body().toStream();
            fail("underlying file should be closed once the operation finished");
        } catch (RuntimeException expected) {
            assertTrue("expected a closed-channel cause, got: " + expected.getCause(),
                    expected.getCause() instanceof IOException);
        }
    }

    @Test
    public void nonReplayableBodyIsLeftUntouchedAndRefreshesSecret() throws Exception {
        OSSClient proxy = buildProxy();

        when(mockInnerClient.putObject(any(PutObjectRequest.class)))
                .thenAnswer(inv -> {
                    PutObjectRequest req = inv.getArgument(0);
                    assertEquals("non-file stream must be left untouched",
                            false, req.body().isReplayable());
                    drain(req.body().toStream());
                    throw invalidAccessKeyId();
                });

        PutObjectRequest request = PutObjectRequest.newBuilder()
                .bucket("verify-bucket-oss2-test").key("k")
                .body(BinaryData.fromStream(new NonReplayableStream(CONTENT), (long) CONTENT.length))
                .build();

        try {
            proxy.putObject(request);
            fail("expected InvalidAccessKeyId to propagate without retry");
        } catch (OperationException e) {
            assertEquals("InvalidAccessKeyId",
                    OssV2PluginAKExpireHandler.findServiceException(e).errorCode());
        }

        verify(mockInnerClient, times(1)).putObject(any(PutObjectRequest.class));
        verify(mockSecretsManagerPlugin, times(1)).refreshSecretInfoAsync("real-my-secret");
    }

    @Test
    public void bodylessRequestRefreshesSecretOnAkError() throws Exception {
        OSSClient proxy = buildProxy();
        when(mockInnerClient.putObject(any(PutObjectRequest.class)))
                .thenThrow(invalidAccessKeyId());

        PutObjectRequest request = PutObjectRequest.newBuilder()
                .bucket("verify-bucket-oss2-test").key("k")
                .build();

        try {
            proxy.putObject(request);
            fail("expected InvalidAccessKeyId");
        } catch (OperationException expected) {
        }
        verify(mockInnerClient, times(1)).putObject(any(PutObjectRequest.class));
        verify(mockSecretsManagerPlugin, times(1)).refreshSecretInfoAsync("real-my-secret");
    }

    @Test
    public void replayableNonFileBodyRefreshesSecretOnAkError() throws Exception {
        OSSClient proxy = buildProxy();
        when(mockInnerClient.putObject(any(PutObjectRequest.class)))
                .thenThrow(invalidAccessKeyId());

        PutObjectRequest request = PutObjectRequest.newBuilder()
                .bucket("verify-bucket-oss2-test").key("k")
                .body(BinaryData.fromBytes(CONTENT))
                .build();

        try {
            proxy.putObject(request);
            fail("expected InvalidAccessKeyId");
        } catch (OperationException expected) {
        }
        verify(mockSecretsManagerPlugin, times(1)).refreshSecretInfoAsync("real-my-secret");
    }

    @Test
    public void nonAkErrorDoesNotRefresh() throws Exception {
        OSSClient proxy = buildProxy();
        when(mockInnerClient.putObject(any(PutObjectRequest.class)))
                .thenThrow(new IllegalStateException("boom"));

        try {
            proxy.putObject(fileRequest(contentFile()));
            fail("expected IllegalStateException");
        } catch (IllegalStateException expected) {
            assertEquals("boom", expected.getMessage());
        }
        verify(mockSecretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
    }

    @Test
    public void nonExceptionThrowableIsPropagated() throws Exception {
        OSSClient proxy = buildProxy();
        AssertionError failure = new AssertionError("fatal");
        when(mockInnerClient.putObject(any(PutObjectRequest.class))).thenThrow(failure);

        try {
            proxy.putObject(fileRequest(contentFile()));
            fail("expected AssertionError");
        } catch (AssertionError expected) {
            assertSame(failure, expected);
        }
        verify(mockSecretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
    }

    @Test
    public void presignDoesNotWrapOrCloseBody() throws Exception {
        OSSClient proxy = buildProxy();
        File f = contentFile();

        ArgumentCaptor<PutObjectRequest> captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        PresignResult result = mock(PresignResult.class);
        when(mockInnerClient.presign(captor.capture())).thenReturn(result);

        try (FileInputStream fis = new FileInputStream(f)) {
            PutObjectRequest request = PutObjectRequest.newBuilder()
                    .bucket("verify-bucket-oss2-test").key("k")
                    .body(BinaryData.fromStream(fis, f.length()))
                    .build();
            assertSame(result, proxy.presign(request));

            assertSame(request, captor.getValue());
            assertSame(request.body(), captor.getValue().body());
            assertEquals(CONTENT.length, fis.available());
        }
    }

    @Test
    public void putObjectFromFileWithFileUsesDefaultOptions() throws Exception {
        OSSClient proxy = buildProxy();
        File f = contentFile();

        ArgumentCaptor<PutObjectRequest> requestCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        ArgumentCaptor<OperationOptions> optionsCaptor = ArgumentCaptor.forClass(OperationOptions.class);
        PutObjectResult ok = PutObjectResult.newBuilder().build();
        when(mockInnerClient.putObject(requestCaptor.capture(), optionsCaptor.capture()))
                .thenAnswer(inv -> {
                    PutObjectRequest req = inv.getArgument(0);
                    assertEquals(true, req.body().isReplayable());
                    assertArrayEquals(CONTENT, drain(req.body().toStream()));
                    return ok;
                });

        PutObjectRequest request = PutObjectRequest.newBuilder()
                .bucket("verify-bucket-oss2-test").key("k")
                .build();
        assertSame(ok, proxy.putObjectFromFile(request, f));

        verify(mockInnerClient, times(1))
                .putObject(any(PutObjectRequest.class), any(OperationOptions.class));
        assertNotNull(optionsCaptor.getValue());
    }

    @Test
    public void putObjectFromFileWithPathUsesDefaultOptions() throws Exception {
        OSSClient proxy = buildProxy();
        File f = contentFile();

        PutObjectResult ok = PutObjectResult.newBuilder().build();
        when(mockInnerClient.putObject(any(PutObjectRequest.class), any(OperationOptions.class)))
                .thenAnswer(inv -> {
                    PutObjectRequest req = inv.getArgument(0);
                    assertArrayEquals(CONTENT, drain(req.body().toStream()));
                    return ok;
                });

        PutObjectRequest request = PutObjectRequest.newBuilder()
                .bucket("verify-bucket-oss2-test").key("k")
                .build();
        assertSame(ok, proxy.putObjectFromFile(request, f.toPath()));
    }

    @Test
    public void putObjectFromFileWithOptionsPassesThemThrough() throws Exception {
        OSSClient proxy = buildProxy();
        File f = contentFile();
        OperationOptions options = OperationOptions.defaults();

        PutObjectResult ok = PutObjectResult.newBuilder().build();
        ArgumentCaptor<OperationOptions> optionsCaptor = ArgumentCaptor.forClass(OperationOptions.class);
        when(mockInnerClient.putObject(any(PutObjectRequest.class), optionsCaptor.capture()))
                .thenReturn(ok);

        PutObjectRequest request = PutObjectRequest.newBuilder()
                .bucket("verify-bucket-oss2-test").key("k")
                .build();
        assertSame(ok, proxy.putObjectFromFile(request, f, options));

        assertSame(options, optionsCaptor.getValue());
    }

    @Test
    public void putObjectFromFileMissingFileWrapsIoException() throws Exception {
        OSSClient proxy = buildProxy();
        File missing = new File(tmp.getRoot(), "missing.bin");

        try {
            proxy.putObjectFromFile(PutObjectRequest.newBuilder()
                    .bucket("verify-bucket-oss2-test").key("k").build(), missing);
            fail("expected OperationException");
        } catch (OperationException e) {
            assertTrue(e.getCause() instanceof IOException);
        }
        verify(mockInnerClient, never())
                .putObject(any(PutObjectRequest.class), any(OperationOptions.class));
    }

    @Test
    public void putObjectFromFileCloseFailureDoesNotReplaceResult() throws Exception {
        OSSClient proxy = buildProxy();
        File f = contentFile();
        PutObjectResult ok = PutObjectResult.newBuilder().build();
        when(mockInnerClient.putObject(any(PutObjectRequest.class), any(OperationOptions.class)))
                .thenReturn(ok);

        FileChannel channel = mock(FileChannel.class);
        when(channel.position()).thenReturn(0L);
        try (MockedConstruction<FileInputStream> construction =
                     mockConstruction(FileInputStream.class, (mockStream, context) -> {
                         when(mockStream.getChannel()).thenReturn(channel);
                         doThrow(new IOException("close failed")).when(mockStream).close();
                     })) {
            PutObjectRequest request = PutObjectRequest.newBuilder()
                    .bucket("verify-bucket-oss2-test").key("k")
                    .build();
            assertSame("a close failure must not mask a successful upload",
                    ok, proxy.putObjectFromFile(request, f));
        }
    }
}