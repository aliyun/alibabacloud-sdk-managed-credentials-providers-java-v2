package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.FileChannelReplayableInputStream;
import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.SecretsManagerOssV2Plugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AKExpireHandler;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPlugin;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.exceptions.OperationException;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.AppendObjectRequest;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.HeadObjectRequest;
import com.aliyun.sdk.service.oss2.models.ListObjectsV2Request;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.ReadableByteChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * 直接覆盖 {@link SecretsManagerOssV2Plugin} 中基于反射的内部实现：
 * 请求体识别、文件请求体包装、访问器缓存与静默清理。
 *
 * <p>在 JDK 19 及以上运行需追加 JVM 参数 {@code -Dnet.bytebuddy.experimental=true}：
 * 本模块依赖 mockito-inline 3.12.4，其 byte-buddy 1.11.13 内嵌 ASM 仅支持到类文件
 * major 版本 62（Java 18）；mock 类型层级包含 JDK 19+ 编译的类时 mock 创建失败。</p>
 */
public class OssV2PluginInternalTest {

    private static final byte[] CONTENT = "internal body".getBytes();

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @BeforeClass
    public static void registerPluginLogger() {
        CommonLoggerTestSupport.register();
    }

    @Before
    public void clearAccessorCache() throws Exception {
        Field cache = SecretsManagerOssV2Plugin.class.getDeclaredField("BODY_ACCESSORS_CACHE");
        cache.setAccessible(true);
        ((Map<?, ?>) cache.get(null)).clear();
    }

    public static class BinaryBodyRequest {
        private final BinaryData body;

        public BinaryBodyRequest(BinaryData body) {
            this.body = body;
        }

        public BinaryData body() {
            return body;
        }

        public Builder toBuilder() {
            return new Builder(this);
        }

        public static class Builder {
            private BinaryData body;

            Builder(BinaryBodyRequest source) {
                this.body = source.body;
            }

            public Builder body(BinaryData value) {
                this.body = value;
                return this;
            }

            public BinaryBodyRequest build() {
                return new BinaryBodyRequest(body);
            }
        }
    }

    /** 异步分支的委托形状：在任何传输发生前返回 future。 */
    public interface AsyncCall {
        CompletableFuture<Object> upload(BinaryBodyRequest request);

        CompletableFuture<Object> ping();
    }

    public static class OptionalBodyRequest {
        private final Optional<BinaryData> body;

        public OptionalBodyRequest(Optional<BinaryData> body) {
            this.body = body;
        }

        public Optional<BinaryData> body() {
            return body;
        }

        public Builder toBuilder() {
            return new Builder(this);
        }

        public static class Builder {
            private BinaryData body;

            Builder(OptionalBodyRequest source) {
                this.body = source.body == null ? null : source.body.orElse(null);
            }

            public Builder body(BinaryData value) {
                this.body = value;
                return this;
            }

            public OptionalBodyRequest build() {
                return new OptionalBodyRequest(Optional.ofNullable(body));
            }
        }
    }

    public static class NullOptionalBodyRequest {
        public Optional<BinaryData> body() {
            return null;
        }

        public Builder toBuilder() {
            return new Builder();
        }

        public static class Builder {
            public Builder body(BinaryData value) {
                return this;
            }

            public NullOptionalBodyRequest build() {
                return new NullOptionalBodyRequest();
            }
        }
    }

    public static class ThrowingBodyRequest {
        public BinaryData body() {
            throw new IllegalStateException("unreadable body");
        }

        public Builder toBuilder() {
            return new Builder();
        }

        public static class Builder {
            public Builder body(BinaryData value) {
                return this;
            }

            public ThrowingBodyRequest build() {
                return new ThrowingBodyRequest();
            }
        }
    }

    public static class FailingBuilder {
        public FailingBuilder body(BinaryData value) {
            return this;
        }

        public FailingBuilder build() {
            return this;
        }
    }

    public static class ThrowingBuilderRequest {
        private final BinaryData body;

        public ThrowingBuilderRequest(BinaryData body) {
            this.body = body;
        }

        public BinaryData body() {
            return body;
        }

        public FailingBuilder toBuilder() {
            throw new IllegalStateException("no builder");
        }
    }

    public static class NoToBuilderRequest {
        public BinaryData body() {
            return null;
        }
    }

    public static class StringBodyRequest {
        public String body() {
            return "not binary";
        }
    }

    /** body() 存在，但 toBuilder() 没有 body(BinaryData)：查找在中途失败。 */
    public static class BodyWithoutBuilderBody {
        public BinaryData body() {
            return null;
        }

        public IncompleteBuilder toBuilder() {
            return new IncompleteBuilder();
        }

        public static class IncompleteBuilder {
            public BodyWithoutBuilderBody build() {
                return new BodyWithoutBuilderBody();
            }
        }
    }

    /** 代理未重新实现的 putObjectFromFile 形状：无参数。 */
    public interface ZeroArgFromFile {
        Object putObjectFromFile();
    }

    /** 代理未重新实现的 putObjectFromFile 形状：单参数。 */
    public interface OneArgFromFile {
        Object putObjectFromFile(Object arg);
    }

    /**
     * 真实的两参数形状，配合 {@code syncClient == false} 使用，用来证明异步代理走委托，
     * 而不是进入同步的 putObjectFromFile 特例分支。
     */
    public interface AsyncShapeFromFile {
        Object putObjectFromFile(PutObjectRequest request, File file);
    }

    /** 用于覆盖代理错误路径的最小同步委托接口。 */
    public interface SyncCall {
        Object call(Object arg);
    }

    /** 代理未重新实现的 putObjectFromFile 形状：路径参数不是 File/Path。 */
    public interface StringPathFromFile {
        Object putObjectFromFile(PutObjectRequest request, String path);
    }

    /** 代理未重新实现的 putObjectFromFile 形状：请求类型不同。 */
    public interface ObjectRequestFromFile {
        Object putObjectFromFile(Object request, File file);
    }

    /** 无法产出流的不可重放 BinaryData。 */
    public static class ThrowingStreamBinaryData extends BinaryData {
        @Override
        public byte[] toBytes() {
            return new byte[0];
        }

        @Override
        public String toString() {
            return "throwing";
        }

        @Override
        public InputStream toStream() {
            throw new IllegalStateException("no stream");
        }

        @Override
        public ByteBuffer toByteBuffer() {
            return null;
        }

        @Override
        public ReadableByteChannel toByteChannel() {
            return null;
        }

        @Override
        public Long getLength() {
            return 0L;
        }

        @Override
        public boolean isReplayable() {
            return false;
        }
    }

    public static class NonReplayableStream extends InputStream {
        private final InputStream delegate = new ByteArrayInputStream(CONTENT);

        @Override
        public boolean markSupported() {
            return false;
        }

        @Override
        public int read() throws IOException {
            return delegate.read();
        }
    }

    private static Object invokePlugin(String name, Class<?>[] parameterTypes, Object... args)
            throws Exception {
        Method method = SecretsManagerOssV2Plugin.class.getDeclaredMethod(name, parameterTypes);
        method.setAccessible(true);
        try {
            return method.invoke(null, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw e;
        }
    }

    private static OperationException invalidAccessKeyIdError() {
        Map<String, String> errorFields = new HashMap<String, String>();
        errorFields.put("Code", "InvalidAccessKeyId");
        ServiceException se = ServiceException.newBuilder()
                .statusCode(403)
                .errorFields(errorFields)
                .build();
        return new OperationException("PutObject", se);
    }

    private static Logger recordingLogger(final List<String> warnings) {
        return mock(Logger.class, invocation -> {
            if ("warn".equals(invocation.getMethod().getName())) {
                warnings.add((String) invocation.getArgument(0));
            }
            return invocation.getMethod().getReturnType() == boolean.class ? Boolean.FALSE : null;
        });
    }

    private static void awaitWarning(List<String> warnings, String prefix) throws Exception {
        long deadline = System.currentTimeMillis() + 2_000L;
        while (System.currentTimeMillis() < deadline) {
            synchronized (warnings) {
                for (String warning : warnings) {
                    if (warning != null && warning.startsWith(prefix)) {
                        return;
                    }
                }
            }
            Thread.sleep(20L);
        }
        throw new AssertionError("warning not logged: " + prefix + " in " + warnings);
    }

    private static Object[] wrapFileBodies(Method method, Object[] args,
                                           List<FileChannelReplayableInputStream> created)
            throws Exception {
        return (Object[]) invokePlugin("wrapFileBodies",
                new Class<?>[]{Method.class, Object[].class, List.class},
                method, args, created);
    }

    private static Object accessorsFor(Class<?> clazz) throws Exception {
        return invokePlugin("accessorsFor", new Class<?>[]{Class.class}, clazz);
    }

    private static boolean available(Object accessors) throws Exception {
        Method method = accessors.getClass().getDeclaredMethod("isAvailable");
        method.setAccessible(true);
        return (Boolean) method.invoke(accessors);
    }

    private static boolean optionalFlag(Object accessors) throws Exception {
        Field field = accessors.getClass().getDeclaredField("bodyOptional");
        field.setAccessible(true);
        return field.getBoolean(accessors);
    }

    private File contentFile() throws IOException {
        File file = File.createTempFile("body", ".bin", tmp.getRoot());
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(CONTENT);
        }
        return file;
    }

    private static BinaryData fileBody(File file) throws IOException {
        return BinaryData.fromStream(new FileInputStream(file), file.length());
    }

    private static BinaryData nonReplayableBody() {
        return BinaryData.fromStream(new NonReplayableStream(), (long) CONTENT.length);
    }

    private static byte[] drain(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[64];
        int n;
        while ((n = in.read(buffer)) != -1) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static InvocationHandler handler(SecretsManagerOssV2Plugin plugin, Object delegate,
                                             String secretName, boolean sync) throws Exception {
        Class<?> handlerClass = Class.forName(
                "com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.SecretsManagerOssV2Plugin$ClientInvocationHandler");
        Constructor<?> constructor = handlerClass.getDeclaredConstructor(
                SecretsManagerOssV2Plugin.class, Object.class, String.class, boolean.class,
                AKExpireHandler.class);
        constructor.setAccessible(true);
        return (InvocationHandler) constructor.newInstance(plugin, delegate, secretName, sync, null);
    }

    /**
     * 把代理依赖的访问器形状钉死在本仓编译所用的 SDK 版本上：某个模型新增或改变了
     * body()/toBuilder() 时必须让本测试失败，而不是在运行时悄悄失去可重试性。
     */
    @Test
    public void accessorsMatchTheRequestModelsOfThisSdkVersion() throws Exception {
        assertTrue("PutObjectRequest carries a BinaryData body",
                available(accessorsFor(PutObjectRequest.class)));
        assertFalse("PutObjectRequest body is not Optional",
                optionalFlag(accessorsFor(PutObjectRequest.class)));
        assertTrue("AppendObjectRequest carries a BinaryData body",
                available(accessorsFor(AppendObjectRequest.class)));
        assertFalse("AppendObjectRequest body is not Optional",
                optionalFlag(accessorsFor(AppendObjectRequest.class)));

        assertFalse(available(accessorsFor(GetObjectRequest.class)));
        assertFalse(available(accessorsFor(DeleteObjectRequest.class)));
        assertFalse(available(accessorsFor(HeadObjectRequest.class)));
        assertFalse(available(accessorsFor(ListObjectsV2Request.class)));
    }

    @Test
    public void accessorsForIncompleteBuilderShapeIsUnavailable() throws Exception {
        assertFalse(available(accessorsFor(BodyWithoutBuilderBody.class)));
    }

    @Test
    public void accessorsForDetectsBothBodyShapes() throws Exception {
        Object binary = accessorsFor(BinaryBodyRequest.class);
        assertTrue(available(binary));
        assertFalse(optionalFlag(binary));

        Object optional = accessorsFor(OptionalBodyRequest.class);
        assertTrue(available(optional));
        assertTrue(optionalFlag(optional));
    }

    @Test
    public void accessorsForRejectsNonBodyShapes() throws Exception {
        assertFalse(available(accessorsFor(StringBodyRequest.class)));
        assertFalse(available(accessorsFor(NoToBuilderRequest.class)));
    }

    @Test
    public void accessorsForCachesPerClass() throws Exception {
        Object first = accessorsFor(BinaryBodyRequest.class);
        Object second = accessorsFor(BinaryBodyRequest.class);
        assertSame(first, second);
    }

    @Test
    public void readBodyHandlesBinaryAndOptional() throws Exception {
        BinaryData binary = BinaryData.fromBytes(CONTENT);
        Object binaryAccessors = accessorsFor(BinaryBodyRequest.class);
        assertSame(binary, invokePlugin("readBody",
                new Class<?>[]{Class.forName(
                        "com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.SecretsManagerOssV2Plugin$BodyAccessors"),
                        Object.class},
                binaryAccessors, new BinaryBodyRequest(binary)));

        Object optionalAccessors = accessorsFor(OptionalBodyRequest.class);
        Class<?> accessorClass = Class.forName(
                "com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.SecretsManagerOssV2Plugin$BodyAccessors");
        assertSame(binary, invokePlugin("readBody",
                new Class<?>[]{accessorClass, Object.class},
                optionalAccessors, new OptionalBodyRequest(Optional.of(binary))));
        assertNull(invokePlugin("readBody",
                new Class<?>[]{accessorClass, Object.class},
                optionalAccessors, new OptionalBodyRequest(Optional.<BinaryData>empty())));
        assertNull(invokePlugin("readBody",
                new Class<?>[]{accessorClass, Object.class},
                accessorsFor(NullOptionalBodyRequest.class), new NullOptionalBodyRequest()));
    }

    @Test
    public void wrapFileBodiesPassesThroughNullAndEmptyArgs() throws Exception {
        Method putObject = OSSClient.class.getMethod("putObject",
                com.aliyun.sdk.service.oss2.models.PutObjectRequest.class);
        assertNull(wrapFileBodies(putObject, null, new ArrayList<FileChannelReplayableInputStream>()));

        Object[] empty = new Object[0];
        assertSame(empty, wrapFileBodies(putObject, empty,
                new ArrayList<FileChannelReplayableInputStream>()));
    }

    @Test
    public void wrapFileBodiesSkipsPresign() throws Exception {
        Method presign = OSSClient.class.getMethod("presign",
                com.aliyun.sdk.service.oss2.models.PutObjectRequest.class);
        Object[] args = new Object[]{new BinaryBodyRequest(fileBody(contentFile()))};
        assertSame(args, wrapFileBodies(presign, args,
                new ArrayList<FileChannelReplayableInputStream>()));
    }

    @Test
    public void wrapFileBodiesSkipsNullUnknownAndBodylessArguments() throws Exception {
        Method putObject = OSSClient.class.getMethod("putObject",
                com.aliyun.sdk.service.oss2.models.PutObjectRequest.class);
        Object[] args = new Object[]{
                null, new StringBodyRequest(), new BinaryBodyRequest(null),
                new OptionalBodyRequest(Optional.<BinaryData>empty())};
        assertSame(args, wrapFileBodies(putObject, args,
                new ArrayList<FileChannelReplayableInputStream>()));
    }

    @Test
    public void wrapFileBodiesLeavesReplayableBodiesUntouched() throws Exception {
        Method putObject = OSSClient.class.getMethod("putObject",
                com.aliyun.sdk.service.oss2.models.PutObjectRequest.class);
        Object[] args = new Object[]{new BinaryBodyRequest(BinaryData.fromBytes(CONTENT))};
        assertSame(args, wrapFileBodies(putObject, args,
                new ArrayList<FileChannelReplayableInputStream>()));
    }

    @Test
    public void wrapFileBodiesLeavesUnstreamableAndNonFileBodiesUntouched() throws Exception {
        Method putObject = OSSClient.class.getMethod("putObject",
                com.aliyun.sdk.service.oss2.models.PutObjectRequest.class);
        Object[] args = new Object[]{
                new BinaryBodyRequest(new ThrowingStreamBinaryData()),
                new BinaryBodyRequest(nonReplayableBody())};
        assertSame(args, wrapFileBodies(putObject, args,
                new ArrayList<FileChannelReplayableInputStream>()));
    }

    @Test
    public void wrapFileBodiesReplacesFileBodyWithReplayableCopy() throws Exception {
        Method putObject = OSSClient.class.getMethod("putObject",
                com.aliyun.sdk.service.oss2.models.PutObjectRequest.class);
        File file = contentFile();
        Object[] args = new Object[]{new BinaryBodyRequest(fileBody(file))};
        List<FileChannelReplayableInputStream> created =
                new ArrayList<FileChannelReplayableInputStream>();

        Object[] result;
        try {
            result = wrapFileBodies(putObject, args, created);
            assertNotSame(args, result);
            BinaryBodyRequest wrapped = (BinaryBodyRequest) result[0];
            assertTrue(wrapped.body().isReplayable());
            assertArrayEquals(CONTENT, drain(wrapped.body().toStream()));
            assertEquals(1, created.size());
        } finally {
            for (FileChannelReplayableInputStream stream : created) {
                stream.closeUnderlying();
            }
        }
    }

    @Test
    public void wrapFileBodiesCopiesOnceForMultipleBodies() throws Exception {
        Method putObject = OSSClient.class.getMethod("putObject",
                com.aliyun.sdk.service.oss2.models.PutObjectRequest.class);
        Object[] args = new Object[]{
                new BinaryBodyRequest(fileBody(contentFile())),
                new BinaryBodyRequest(fileBody(contentFile()))};
        List<FileChannelReplayableInputStream> created =
                new ArrayList<FileChannelReplayableInputStream>();

        try {
            Object[] result = wrapFileBodies(putObject, args, created);
            assertNotSame(args, result);
            assertEquals(2, result.length);
            assertEquals(2, created.size());
            assertTrue(((BinaryBodyRequest) result[0]).body().isReplayable());
            assertTrue(((BinaryBodyRequest) result[1]).body().isReplayable());
        } finally {
            for (FileChannelReplayableInputStream stream : created) {
                stream.closeUnderlying();
            }
        }
    }

    @Test
    public void wrapFileBodiesKeepsCallSafeWhenBuilderThrows() throws Exception {
        Method putObject = OSSClient.class.getMethod("putObject",
                com.aliyun.sdk.service.oss2.models.PutObjectRequest.class);
        Object[] args = new Object[]{new ThrowingBuilderRequest(fileBody(contentFile()))};
        List<FileChannelReplayableInputStream> created =
                new ArrayList<FileChannelReplayableInputStream>();

        try {
            assertSame(args, wrapFileBodies(putObject, args, created));
            assertEquals(1, created.size());
        } finally {
            for (FileChannelReplayableInputStream stream : created) {
                stream.closeUnderlying();
            }
        }
    }

    @Test
    public void wrapFailureWarnsOnlyOncePerRequestClass() throws Exception {
        Field logged = SecretsManagerOssV2Plugin.class
                .getDeclaredField("WRAP_FAILURE_WARNING_LOGGED");
        logged.setAccessible(true);
        ((java.util.Set<?>) logged.get(null)).clear();

        List<String> warnings = Collections.synchronizedList(new ArrayList<String>());
        CommonLoggerTestSupport.register(recordingLogger(warnings));
        List<FileChannelReplayableInputStream> created =
                new ArrayList<FileChannelReplayableInputStream>();
        try {
            Method putObject = OSSClient.class.getMethod("putObject",
                    com.aliyun.sdk.service.oss2.models.PutObjectRequest.class);
            for (int i = 0; i < 2; i++) {
                Object[] args = new Object[]{new ThrowingBuilderRequest(fileBody(contentFile()))};
                assertSame(args, wrapFileBodies(putObject, args, created));
            }

            int count = 0;
            for (String warning : warnings) {
                if (warning != null && warning.startsWith("Could not make the request body")) {
                    count++;
                }
            }
            assertEquals("one warning per request class, not per call", 1, count);
        } finally {
            CommonLoggerTestSupport.register();
            for (FileChannelReplayableInputStream stream : created) {
                stream.closeUnderlying();
            }
        }
    }

    @Test
    public void closeQuietlyEmptyListIsNoOp() throws Exception {
        invokePlugin("closeQuietly", new Class<?>[]{List.class},
                Collections.<FileChannelReplayableInputStream>emptyList());
    }

    @Test
    public void closeQuietlyClosesStreamsAndSwallowsErrors() throws Exception {
        List<FileChannelReplayableInputStream> streams =
                new ArrayList<FileChannelReplayableInputStream>();

        File file = contentFile();
        FileChannelReplayableInputStream real =
                new FileChannelReplayableInputStream(new FileInputStream(file));
        streams.add(real);

        FileChannel channel = mock(FileChannel.class);
        when(channel.position()).thenReturn(0L);
        FileInputStream throwing = mock(FileInputStream.class);
        when(throwing.getChannel()).thenReturn(channel);
        doThrow(new IOException("close failed")).when(throwing).close();
        streams.add(new FileChannelReplayableInputStream(throwing));

        invokePlugin("closeQuietly", new Class<?>[]{List.class}, streams);

        try {
            real.read();
            fail("real stream should have been closed");
        } catch (IOException expected) {
        }
        verify(throwing).close();
    }

    @Test
    public void handlerCloseWithEmptyArgsDeregisters() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        InvocationHandler handler = handler(plugin, mock(OSSClient.class), "real-secret", true);
        Object proxy = mock(OSSClient.class);

        Object result = handler.invoke(proxy, AutoCloseable.class.getMethod("close"), new Object[0]);

        assertNull(result);
        verify(secretsManagerPlugin).closeSecretsManagerPluginUpdaterAndClient("real-secret", proxy);
    }

    @Test
    public void handlerCloseWithNullArgsDeregisters() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        InvocationHandler handler = handler(plugin, mock(OSSClient.class), "real-secret", true);
        Object proxy = mock(OSSClient.class);

        handler.invoke(proxy, AutoCloseable.class.getMethod("close"), null);

        verify(secretsManagerPlugin).closeSecretsManagerPluginUpdaterAndClient("real-secret", proxy);
    }

    /**
     * 关闭钩子只在精确的无参形状上触发。任何其他名为 {@code close} 的调用都不按钩子
     * 处理，因此客户端不会被注销；调用转给委托，由委托自身的参数个数检查把错误暴露给
     * 调用方（此处是无参 mock 抛出的 {@link IllegalArgumentException}）。本测试钉住的
     * 是“不注销”，而不是“调用成功”——该测试此前的名称声称委托成功，实则不然。
     */
    @Test
    public void handlerCloseWithUnexpectedArgsThrowsAndDoesNotDeregister() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        OSSClient delegate = mock(OSSClient.class);
        InvocationHandler handler = handler(plugin, delegate, "real-secret", true);
        Object proxy = mock(OSSClient.class);

        try {
            handler.invoke(proxy, AutoCloseable.class.getMethod("close"), new Object[]{null});
            fail("expected IllegalArgumentException from the arity mismatch");
        } catch (IllegalArgumentException expected) {
        }

        verify(secretsManagerPlugin, never())
                .closeSecretsManagerPluginUpdaterAndClient(anyString(), any());
    }

    @Test
    public void handlerAsyncFileBodyClosesOnlyAfterFutureCompletes() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        AsyncCall delegate = mock(AsyncCall.class);
        CompletableFuture<Object> future = new CompletableFuture<Object>();
        when(delegate.upload(any(BinaryBodyRequest.class))).thenReturn(future);
        InvocationHandler handler = handler(plugin, delegate, "real-secret", false);

        File file = contentFile();
        FileInputStream raw = new FileInputStream(file);
        BinaryBodyRequest request = new BinaryBodyRequest(
                BinaryData.fromStream(raw, file.length()));

        Object result = handler.invoke(mock(AsyncCall.class),
                AsyncCall.class.getMethod("upload", BinaryBodyRequest.class),
                new Object[]{request});

        assertSame(future, result);
        assertTrue("file must stay open while the async transfer is still running",
                raw.getChannel().isOpen());

        future.complete("done");
        assertFalse("file must be closed once the future completes",
                raw.getChannel().isOpen());
    }

    @Test
    public void handlerAsyncCallWithoutBodyReturnsFutureUntouched() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        AsyncCall delegate = mock(AsyncCall.class);
        CompletableFuture<Object> future = CompletableFuture.<Object>completedFuture("ok");
        when(delegate.ping()).thenReturn(future);
        InvocationHandler handler = handler(plugin, delegate, "real-secret", false);

        Object result = handler.invoke(mock(AsyncCall.class),
                AsyncCall.class.getMethod("ping"), null);

        assertSame(future, result);
    }

    /**
     * {@code syncClient == false} 时必须跳过 putObjectFromFile 特例，即使参数形状与特例
     * 要求的完全一致。这是唯一以匹配形状走到该判断的测试；其他异步测试调用的是别的
     * 方法，只会命中方法名的短路分支。
     */
    @Test
    public void handlerAsyncClientDelegatesPutObjectFromFileInsteadOfReimplementing() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        AsyncShapeFromFile delegate = mock(AsyncShapeFromFile.class);
        when(delegate.putObjectFromFile(any(PutObjectRequest.class), any(File.class)))
                .thenReturn("async-delegated");
        InvocationHandler handler = handler(plugin, delegate, "real-secret", false);

        Object result = handler.invoke(mock(AsyncShapeFromFile.class),
                AsyncShapeFromFile.class.getMethod("putObjectFromFile",
                        PutObjectRequest.class, File.class),
                new Object[]{PutObjectRequest.newBuilder().bucket("b").key("k").build(),
                        contentFile()});

        assertEquals("async-delegated", result);
        verify(secretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
    }

    @Test
    public void handlerNonCloseMethodDelegates() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        OSSClient delegate = mock(OSSClient.class);
        when(delegate.toString()).thenReturn("delegate");
        InvocationHandler handler = handler(plugin, delegate, "real-secret", true);

        Object result = handler.invoke(mock(OSSClient.class), Object.class.getMethod("toString"), null);

        assertEquals("delegate", result);
    }

    @Test
    public void handlerEqualsFollowsProxyIdentity() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        InvocationHandler handler = handler(plugin, mock(OSSClient.class), "real-secret", true);
        Object proxy = mock(OSSClient.class);
        Method equals = Object.class.getMethod("equals", Object.class);

        assertTrue("a proxy must be equal to itself",
                (Boolean) handler.invoke(proxy, equals, new Object[]{proxy}));
        assertFalse("different proxies are different clients",
                (Boolean) handler.invoke(proxy, equals, new Object[]{mock(OSSClient.class)}));
        assertFalse((Boolean) handler.invoke(proxy, equals, new Object[]{null}));
    }

    @Test
    public void handlerHashCodeFollowsProxyIdentity() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        InvocationHandler handler = handler(plugin, mock(OSSClient.class), "real-secret", true);
        Object proxy = mock(OSSClient.class);

        assertEquals(System.identityHashCode(proxy),
                handler.invoke(proxy, Object.class.getMethod("hashCode"), null));
    }

    @Test
    public void handlerPutObjectFromFileWithNonRequestFirstArgFallsThrough() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        ObjectRequestFromFile delegate = mock(ObjectRequestFromFile.class);
        when(delegate.putObjectFromFile(any(), any(File.class))).thenReturn("delegated");
        InvocationHandler handler = handler(plugin, delegate, "real-secret", true);

        Object result = handler.invoke(mock(ObjectRequestFromFile.class),
                ObjectRequestFromFile.class.getMethod("putObjectFromFile", Object.class, File.class),
                new Object[]{"not-a-request", contentFile()});

        assertEquals("delegated", result);
        verify(secretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
    }

    @Test
    public void handlerPutObjectFromFileWithNonFileSecondArgFallsThrough() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        StringPathFromFile delegate = mock(StringPathFromFile.class);
        when(delegate.putObjectFromFile(any(PutObjectRequest.class), anyString()))
                .thenReturn("delegated");
        InvocationHandler handler = handler(plugin, delegate, "real-secret", true);

        Object result = handler.invoke(mock(StringPathFromFile.class),
                StringPathFromFile.class.getMethod("putObjectFromFile",
                        PutObjectRequest.class, String.class),
                new Object[]{PutObjectRequest.newBuilder().bucket("b").key("k").build(), "path"});

        assertEquals("delegated", result);
        verify(secretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
    }

    /**
     * 零参数重载：{@code isPutObjectFromFileCall} 必须在 {@code args == null} 判断处拒绝。
     * 本测试与下面的一参数测试是该判断两个分支的唯一覆盖——删掉任一都会让模块的 JaCoCo
     * 分支门禁（设为 1.00）失败。
     */
    @Test
    public void handlerPutObjectFromFileWithNoArgsFallsThrough() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        ZeroArgFromFile delegate = mock(ZeroArgFromFile.class);
        when(delegate.putObjectFromFile()).thenReturn("delegated");
        InvocationHandler handler = handler(plugin, delegate, "real-secret", true);

        Object result = handler.invoke(mock(ZeroArgFromFile.class),
                ZeroArgFromFile.class.getMethod("putObjectFromFile"), null);

        assertEquals("delegated", result);
        verify(secretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
    }

    /** 单参数重载：在 {@code args.length < 2} 判断处被拒绝。见上一测试。 */
    @Test
    public void handlerPutObjectFromFileWithOneArgFallsThrough() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        OneArgFromFile delegate = mock(OneArgFromFile.class);
        when(delegate.putObjectFromFile(any())).thenReturn("delegated");
        InvocationHandler handler = handler(plugin, delegate, "real-secret", true);

        Object result = handler.invoke(mock(OneArgFromFile.class),
                OneArgFromFile.class.getMethod("putObjectFromFile", Object.class),
                new Object[]{null});

        assertEquals("delegated", result);
        verify(secretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
    }

    private static Object invokeSync(InvocationHandler handler) throws Throwable {
        return handler.invoke(mock(SyncCall.class),
                SyncCall.class.getMethod("call", Object.class), new Object[]{null});
    }

    @Test
    public void handlerAsksThePluginForEveryAkExpireError() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        SyncCall delegate = mock(SyncCall.class);
        when(delegate.call(any())).thenThrow(invalidAccessKeyIdError());
        InvocationHandler handler = handler(plugin, delegate, "real-secret", true);

        for (int i = 0; i < 2; i++) {
            try {
                invokeSync(handler);
                fail("expected InvalidAccessKeyId");
            } catch (OperationException expected) {
                assertEquals("InvalidAccessKeyId",
                        OssV2PluginAKExpireHandler.findServiceException(expected).errorCode());
            }
        }

        verify(secretsManagerPlugin, times(2)).refreshSecretInfoAsync("real-secret");
    }

    @Test
    public void handlerDoesNotRefreshForNonAkError() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        SyncCall delegate = mock(SyncCall.class);
        when(delegate.call(any())).thenThrow(new IllegalStateException("boom"));
        InvocationHandler handler = handler(plugin, delegate, "real-secret", true);

        try {
            invokeSync(handler);
            fail("expected IllegalStateException");
        } catch (IllegalStateException expected) {
            assertEquals("boom", expected.getMessage());
        }
        verify(secretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
    }

    @Test
    public void handlerDoesNotRefreshForNonExceptionThrowable() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        SyncCall delegate = mock(SyncCall.class);
        AssertionError failure = new AssertionError("fatal");
        when(delegate.call(any())).thenThrow(failure);
        InvocationHandler handler = handler(plugin, delegate, "real-secret", true);

        try {
            invokeSync(handler);
            fail("expected AssertionError");
        } catch (AssertionError expected) {
            assertSame(failure, expected);
        }
        verify(secretsManagerPlugin, never()).refreshSecretInfoAsync(anyString());
    }

    private static InvocationHandler asyncHandler(SecretsManagerOssV2Plugin plugin,
                                                  AsyncCall delegate) throws Exception {
        return handler(plugin, delegate, "real-secret", false);
    }

    private static CompletableFuture<Object> invokeAsync(InvocationHandler handler,
                                                         AsyncCall delegate) throws Throwable {
        CompletableFuture<Object> future = new CompletableFuture<Object>();
        when(delegate.upload(any(BinaryBodyRequest.class))).thenReturn(future);
        Object result = handler.invoke(mock(AsyncCall.class),
                AsyncCall.class.getMethod("upload", BinaryBodyRequest.class),
                new Object[]{new BinaryBodyRequest(null)});
        assertSame(future, result);
        return future;
    }

    @Test
    public void handlerAsyncFailureRefreshesSecretOnAkExpire() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        AsyncCall delegate = mock(AsyncCall.class);
        InvocationHandler handler = asyncHandler(plugin, delegate);
        CompletableFuture<Object> future = invokeAsync(handler, delegate);

        future.completeExceptionally(invalidAccessKeyIdError());

        verify(secretsManagerPlugin, timeout(2_000)).refreshSecretInfoAsync("real-secret");
        plugin.destroy();
    }

    @Test
    public void handlerAsyncFailureDoesNotRefreshForNonAkError() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        AsyncCall delegate = mock(AsyncCall.class);
        InvocationHandler handler = asyncHandler(plugin, delegate);
        CompletableFuture<Object> future = invokeAsync(handler, delegate);

        future.completeExceptionally(new IllegalStateException("boom"));

        verify(secretsManagerPlugin, after(200).never()).refreshSecretInfoAsync(anyString());
        plugin.destroy();
    }

    @Test
    public void handlerAsyncFailureIgnoresNonExceptionError() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        AsyncCall delegate = mock(AsyncCall.class);
        InvocationHandler handler = asyncHandler(plugin, delegate);
        CompletableFuture<Object> future = invokeAsync(handler, delegate);

        future.completeExceptionally(new AssertionError("fatal"));

        verify(secretsManagerPlugin, after(200).never()).refreshSecretInfoAsync(anyString());
        plugin.destroy();
    }

    @Test
    public void handlerAsyncFailureAfterDestroyIsIgnored() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        AsyncCall delegate = mock(AsyncCall.class);
        InvocationHandler handler = asyncHandler(plugin, delegate);
        CompletableFuture<Object> future = invokeAsync(handler, delegate);

        plugin.destroy();
        future.completeExceptionally(invalidAccessKeyIdError());

        verify(secretsManagerPlugin, after(200).never()).refreshSecretInfoAsync(anyString());
    }

    @Test
    public void handlerAsyncRefreshFailureIsLoggedNotThrown() throws Throwable {
        AliyunSDKSecretsManagerPlugin secretsManagerPlugin = mock(AliyunSDKSecretsManagerPlugin.class);
        doThrow(new IllegalStateException("kms down"))
                .when(secretsManagerPlugin).refreshSecretInfoAsync("real-secret");
        SecretsManagerOssV2Plugin plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
        AsyncCall delegate = mock(AsyncCall.class);
        InvocationHandler handler = asyncHandler(plugin, delegate);
        CompletableFuture<Object> future = invokeAsync(handler, delegate);

        List<String> warnings = Collections.synchronizedList(new ArrayList<String>());
        CommonLoggerTestSupport.register(recordingLogger(warnings));
        try {
            future.completeExceptionally(invalidAccessKeyIdError());
            awaitWarning(warnings, "Failed to refresh the secret");
        } finally {
            CommonLoggerTestSupport.register();
            plugin.destroy();
        }
    }
}