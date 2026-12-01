package com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.OssV2PluginAKExpireHandler;

import com.aliyun.kms.secretsmanager.plugin.v2.common.AKExpireHandler;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPlugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.SecretsManagerPluginCredentialUpdater;
import com.aliyun.kms.secretsmanager.plugin.v2.common.auth.SecretsManagerPluginCredentials;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.CredentialsUtils;
import com.aliyun.sdk.service.oss2.BaseClientBuilder;
import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.OSSAsyncClientBuilder;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.aliyun.sdk.service.oss2.OSSDualClient;
import com.aliyun.sdk.service.oss2.OSSDualClientBuilder;
import com.aliyun.sdk.service.oss2.OperationOptions;
import com.aliyun.sdk.service.oss2.credentials.Credentials;
import com.aliyun.sdk.service.oss2.exceptions.OperationException;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.retry.Retryer;
import com.aliyun.sdk.service.oss2.retry.StandardRetryer;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import com.aliyuncs.kms.secretsmanager.client.v2.exception.CacheSecretException;
import com.aliyuncs.kms.secretsmanager.client.v2.model.SecretInfo;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CacheClientConstant;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CommonLogger;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 带托管凭据的 OSS v2 客户端。
 *
 * <p>AK 过期重试位于 SDK 中间件栈中，由 {@link OssV2PluginRetryer} 承担。代理只处理
 * SDK 无法处理的部分：让文件型请求体可重放、关闭时注销更新器，以及异步调用在中间件
 * 放弃之后失败时刷新凭据（异步失败不会穿过代理抛出）。</p>
 *
 * <p><b>内部实现，不属于对外 API</b>：由 {@code SecretsManagerOssV2PluginManager} 使用，
 * 随时可能调整。</p>
 */
public class SecretsManagerOssV2Plugin {

    private static final Set<Class<? extends SecretsManagerPluginCredentialUpdater>> pluginCredentialUpdaterSet = new HashSet<>();

    /**
     * 内置重试器的总尝试次数：初次调用加两次重试。一次刷新会消耗一次尝试，重试器会
     * 驱逐空闲连接，使重试无法复用 OSS 在 403 之后关闭的 socket；第三次尝试是为插件
     * 无法驱逐连接的传输层预留的余量（例如调用方提供的非 Apache5 {@code HttpClient}）。
     */
    private static final int DEFAULT_RETRY_MAX_ATTEMPTS = 3;

    private static final String REFRESH_THREAD_NAME = "oss2-plugin-secret-refresh";

    /** SDK 仅在 {@code attemptsDone + 1 < maxAttempts} 时才会询问重试器。 */
    private static final int MIN_RETRY_MAX_ATTEMPTS = 2;

    private static final String METHOD_CLOSE = "close";
    private static final String METHOD_EQUALS = "equals";
    private static final String METHOD_HASH_CODE = "hashCode";
    private static final String METHOD_PUT_OBJECT_FROM_FILE = "putObjectFromFile";
    private static final String METHOD_PRESIGN = "presign";
    private static final String METHOD_BODY = "body";
    private static final String METHOD_TO_BUILDER = "toBuilder";
    private static final String METHOD_BUILD = "build";
    private static final String OPERATION_PUT_OBJECT = "PutObject";

    /** {@code putObjectFromFile(request, fileOrPath, [options])} 签名中的参数位置。 */
    private static final int ARG_REQUEST = 0;
    private static final int ARG_FILE_OR_PATH = 1;
    private static final int ARG_OPTIONS = 2;
    private static final int MIN_PUT_OBJECT_FROM_FILE_ARGS = 2;

    private static final AtomicBoolean EVICTION_UNAVAILABLE_WARNING_LOGGED = new AtomicBoolean(false);

    private static final Set<Class<?>> WRAP_FAILURE_WARNING_LOGGED =
            Collections.newSetFromMap(new ConcurrentHashMap<Class<?>, Boolean>());

    private static final String EVICTION_UNAVAILABLE_WARNING =
            "OSS v2 transport is not the SDK's Apache5 client: after an AK refresh the retry "
                    + "cannot evict idle connections and may reuse a socket OSS closed after the 403 "
                    + "(NoHttpResponseException). Pass the Apache5 transport directly, or set "
                    + "validateAfterInactivity(TimeValue.ZERO_MILLISECONDS) on the connection manager.";

    private AliyunSDKSecretsManagerPlugin secretsManagerPlugin;

    /**
     * 让失败驱动的刷新触发避开 SDK 回调/事件循环线程，并为每个客户端提供一条守护线程。
     * KMS 调用本身运行在插件的刷新执行器上，因此该任务只是一次非阻塞的转交。使用守护线程，
     * 避免从未关闭的客户端把 JVM 挂住。
     */
    private final ExecutorService refreshExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, REFRESH_THREAD_NAME);
        thread.setDaemon(true);
        return thread;
    });

    static {
        pluginCredentialUpdaterSet.add(OssV2PluginCredentialUpdater.class);
    }

    /**
     * 供 Spring Bean 使用。
     */
    public SecretsManagerOssV2Plugin() {
    }

    public SecretsManagerOssV2Plugin(AliyunSDKSecretsManagerPlugin secretsManagerPlugin) {
        this.secretsManagerPlugin = secretsManagerPlugin;
    }

    /**
     * 供 Spring Bean 使用。
     */
    public void setSecretsManagerPlugin(AliyunSDKSecretsManagerPlugin secretsManagerPlugin) {
        this.secretsManagerPlugin = secretsManagerPlugin;
    }

    /**
     * 基于已配置的原生构建器构建客户端。构建器上设置的重试器会被替换；如需保留，
     * 请使用下面的重载。
     */
    public OSSClient getOssV2Client(OSSClientBuilder builder, String secretName) throws CacheSecretException {
        return getOssV2Client(builder, secretName, null, null, null);
    }

    public OSSClient getOssV2Client(OSSClientBuilder builder, String secretName,
                                    AKExpireHandler<Exception> akExpireHandler) throws CacheSecretException {
        return getOssV2Client(builder, secretName, null, null, akExpireHandler);
    }

    /**
     * 把调用方的重试器组合进 AK 过期重试器。重试器为 {@code null} 时使用
     * {@link StandardRetryer} 与 {@code retryMaxAttempts}（默认 3：两次重试）。
     */
    public OSSClient getOssV2Client(OSSClientBuilder builder, String secretName,
                                    Retryer retryer, Integer retryMaxAttempts) throws CacheSecretException {
        return getOssV2Client(builder, secretName, retryer, retryMaxAttempts, null);
    }

    /**
     * 同上，并可传入调用方的 AK 过期判定器。传入 {@code null} 时沿用内置的
     * {@link OssV2PluginAKExpireHandler}。
     */
    public OSSClient getOssV2Client(OSSClientBuilder builder, String secretName,
                                    Retryer retryer, Integer retryMaxAttempts,
                                    AKExpireHandler<Exception> akExpireHandler) throws CacheSecretException {
        if (builder == null) {
            throw new IllegalArgumentException("Missing parameter builder");
        }
        return buildWithManagedCredentials(secretName, builder, retryer, retryMaxAttempts,
                akExpireHandler, new ProxyFactory<OSSClient>() {
                    @Override
                    public OSSClient create(OSSClient innerClient, String realSecretName,
                                            AKExpireHandler<Exception> handler) {
                        return createClientProxy(innerClient, realSecretName, handler);
                    }
                });
    }

    public OSSAsyncClient getOssV2AsyncClient(OSSAsyncClientBuilder builder, String secretName)
            throws CacheSecretException {
        return getOssV2AsyncClient(builder, secretName, null, null, null);
    }

    public OSSAsyncClient getOssV2AsyncClient(OSSAsyncClientBuilder builder, String secretName,
                                              AKExpireHandler<Exception> akExpireHandler)
            throws CacheSecretException {
        return getOssV2AsyncClient(builder, secretName, null, null, akExpireHandler);
    }

    public OSSAsyncClient getOssV2AsyncClient(OSSAsyncClientBuilder builder, String secretName,
                                              Retryer retryer, Integer retryMaxAttempts)
            throws CacheSecretException {
        return getOssV2AsyncClient(builder, secretName, retryer, retryMaxAttempts, null);
    }

    public OSSAsyncClient getOssV2AsyncClient(OSSAsyncClientBuilder builder, String secretName,
                                              Retryer retryer, Integer retryMaxAttempts,
                                              AKExpireHandler<Exception> akExpireHandler)
            throws CacheSecretException {
        if (builder == null) {
            throw new IllegalArgumentException("Missing parameter builder");
        }
        return buildWithManagedCredentials(secretName, builder, retryer, retryMaxAttempts,
                akExpireHandler, new ProxyFactory<OSSAsyncClient>() {
                    @Override
                    public OSSAsyncClient create(OSSAsyncClient innerClient, String realSecretName,
                                                 AKExpireHandler<Exception> handler) {
                        return createAsyncClientProxy(innerClient, realSecretName, handler);
                    }
                });
    }

    /**
     * 构建双栈客户端：同一对象同时实现 {@link OSSClient} 与
     * {@link com.aliyun.sdk.service.oss2.OSSAsyncClient}。重试与流处理与单模式客户端相同；
     * 请通过 {@link #closeOssV2Client} 关闭。
     */
    public OSSDualClient getOssV2DualClient(OSSDualClientBuilder builder, String secretName,
                                            Retryer retryer, Integer retryMaxAttempts,
                                            AKExpireHandler<Exception> akExpireHandler)
            throws CacheSecretException {
        if (builder == null) {
            throw new IllegalArgumentException("Missing parameter builder");
        }
        return buildWithManagedCredentials(secretName, builder, retryer, retryMaxAttempts,
                akExpireHandler, new ProxyFactory<OSSDualClient>() {
                    @Override
                    public OSSDualClient create(OSSDualClient innerClient, String realSecretName,
                                                AKExpireHandler<Exception> handler) {
                        return createDualClientProxy(innerClient, realSecretName, handler);
                    }
                });
    }

    public void closeOssV2Client(OSSClient ossClient, String secretName) throws IOException {
        String realSecretName = this.secretsManagerPlugin.getSecretName(secretName);
        secretsManagerPlugin.closeSecretsManagerPluginUpdaterAndClient(realSecretName, ossClient);
    }

    public void closeOssV2AsyncClient(OSSAsyncClient ossClient, String secretName) throws IOException {
        String realSecretName = this.secretsManagerPlugin.getSecretName(secretName);
        secretsManagerPlugin.closeSecretsManagerPluginUpdaterAndClient(realSecretName, ossClient);
    }

    public void destroy() throws IOException {
        refreshExecutor.shutdownNow();
        secretsManagerPlugin.closeSecretsManagerPluginUpdaterAndClient(pluginCredentialUpdaterSet);
    }

    private <C extends AutoCloseable> C buildWithManagedCredentials(String secretName,
            BaseClientBuilder<?, C> builder, Retryer retryer, Integer retryMaxAttempts,
            AKExpireHandler<Exception> akExpireHandler, ProxyFactory<C> proxyFactory)
            throws CacheSecretException {
        String realSecretName = this.secretsManagerPlugin.getSecretName(secretName);
        SecretInfo secretInfo = secretsManagerPlugin.getSecretInfo(realSecretName);
        SecretsManagerPluginCredentials credentials =
                CredentialsUtils.generateCredentialsBySecret(secretInfo.getSecretValue());
        OssV2PluginCredentialsProvider provider = new OssV2PluginCredentialsProvider(
                new Credentials(credentials.getAccessKeyId(), credentials.getAccessKeySecret()));

        builder.credentialsProvider(provider);
        OssV2PluginRetryer pluginRetryer = createRetryer(retryer, retryMaxAttempts, realSecretName,
                akExpireHandler);
        builder.retryer(pluginRetryer);

        C innerClient = builder.build();
        Runnable idleConnectionEvictor = OssV2TransportEvictor.resolve(innerClient);
        if (idleConnectionEvictor == null) {
            warnEvictionUnavailableOnce();
        }
        pluginRetryer.setIdleConnectionEvictor(idleConnectionEvictor);
        C client = proxyFactory.create(innerClient, realSecretName, akExpireHandler);

        OssV2PluginCredentialUpdater<C> updater =
                new OssV2PluginCredentialUpdater<C>(client, innerClient, provider);
        secretsManagerPlugin.registerSecretsManagerPluginUpdater(realSecretName, updater);
        return client;
    }

    /**
     * 每个 JVM 只发一次驱逐不可用的提示。反射驱逐器仅识别 SDK 自带的 Apache5 传输；
     * 调用方的包装会静默使其失效，若没有该告警，唯一症状只是 AK 过期重试期间偶发的
     * 传输错误。
     */
    private static void warnEvictionUnavailableOnce() {
        if (EVICTION_UNAVAILABLE_WARNING_LOGGED.compareAndSet(false, true)) {
            CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME)
                    .warnf(EVICTION_UNAVAILABLE_WARNING);
        }
    }

    private OssV2PluginRetryer createRetryer(Retryer userRetryer, Integer retryMaxAttempts,
                                              String realSecretName,
                                              AKExpireHandler<Exception> akExpireHandler) {
        if (userRetryer != null && retryMaxAttempts != null) {
            throw new IllegalArgumentException(
                    "retryer and retryMaxAttempts are mutually exclusive; "
                            + "set maxAttempts on the custom Retryer instead");
        }
        Retryer delegate = userRetryer;
        if (delegate == null) {
            int maxAttempts = retryMaxAttempts != null ? retryMaxAttempts : DEFAULT_RETRY_MAX_ATTEMPTS;
            requireRetryableBudget(maxAttempts);
            delegate = StandardRetryer.newBuilder().maxAttempts(maxAttempts).build();
        } else {
            requireRetryableBudget(delegate.maxAttempts());
        }
        return new OssV2PluginRetryer(delegate, this.secretsManagerPlugin, realSecretName,
                akExpireHandler);
    }

    private static void requireRetryableBudget(int maxAttempts) {
        if (maxAttempts < MIN_RETRY_MAX_ATTEMPTS) {
            throw new IllegalArgumentException(
                    "maxAttempts must be at least " + MIN_RETRY_MAX_ATTEMPTS
                            + " (the initial call plus one retry); got " + maxAttempts
                            + ". A one-attempt budget never consults the retryer, so an expired "
                            + "AK cannot be refreshed.");
        }
    }

    private OSSClient createClientProxy(final OSSClient delegate, final String realSecretName,
                                        AKExpireHandler<Exception> akExpireHandler) {
        return (OSSClient) Proxy.newProxyInstance(
                OSSClient.class.getClassLoader(),
                new Class<?>[]{OSSClient.class},
                new ClientInvocationHandler(delegate, realSecretName, true,
                        akExpireHandler));
    }

    private OSSAsyncClient createAsyncClientProxy(final OSSAsyncClient delegate,
                                                  final String realSecretName,
                                                  AKExpireHandler<Exception> akExpireHandler) {
        return (OSSAsyncClient) Proxy.newProxyInstance(
                OSSAsyncClient.class.getClassLoader(),
                new Class<?>[]{OSSAsyncClient.class},
                new ClientInvocationHandler(delegate, realSecretName, false,
                        akExpireHandler));
    }

    private OSSDualClient createDualClientProxy(final OSSDualClient delegate,
                                                final String realSecretName,
                                                AKExpireHandler<Exception> akExpireHandler) {
        return (OSSDualClient) Proxy.newProxyInstance(
                OSSDualClient.class.getClassLoader(),
                new Class<?>[]{OSSDualClient.class},
                new ClientInvocationHandler(delegate, realSecretName, true,
                        akExpireHandler));
    }

    /** 处理关闭、putObjectFromFile 重放、文件请求体包装以及 AK 过期兜底。 */
    private final class ClientInvocationHandler implements InvocationHandler {

        private final Object delegate;
        private final String realSecretName;
        private final boolean syncClient;
        private final AKExpireHandler<Exception> akExpireHandler;

        private ClientInvocationHandler(Object delegate, String realSecretName, boolean syncClient,
                                        AKExpireHandler<Exception> akExpireHandler) {
            this.delegate = delegate;
            this.realSecretName = realSecretName;
            this.syncClient = syncClient;
            OssV2PluginAKExpireHandler defaultAkExpireHandler = new OssV2PluginAKExpireHandler();
            this.akExpireHandler = akExpireHandler != null ? akExpireHandler : defaultAkExpireHandler;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return invokeObjectMethod(proxy, method, args);
            }

            if (METHOD_CLOSE.equals(method.getName()) && (args == null || args.length == 0)) {
                secretsManagerPlugin.closeSecretsManagerPluginUpdaterAndClient(realSecretName, proxy);
                return null;
            }

            if (syncClient && METHOD_PUT_OBJECT_FROM_FILE.equals(method.getName())
                    && isPutObjectFromFileCall(args)) {
                return putObjectFromFile(args);
            }

            List<FileChannelReplayableInputStream> created =
                    new ArrayList<FileChannelReplayableInputStream>();
            Object[] invokeArgs = wrapFileBodies(method, args, created);
            try {
                Object result = invokeDelegate(method, invokeArgs);
                completeAsync(result, created);
                return result;
            } catch (Throwable t) {
                refreshOnAKExpire(t);
                closeQuietly(created);
                throw t;
            }
        }

        /**
         * {@code equals} 与 {@code hashCode} 必须遵循代理自身的身份；转发给被代理对象会破坏
         * 自反性以及基于哈希的集合。{@code toString} 仍取自被代理对象，因为它描述端点与
         * 客户端状态。
         */
        private Object invokeObjectMethod(Object proxy, Method method, Object[] args)
                throws Throwable {
            if (METHOD_EQUALS.equals(method.getName())) {
                return proxy == args[0];
            }
            if (METHOD_HASH_CODE.equals(method.getName())) {
                return System.identityHashCode(proxy);
            }
            return invokeDelegate(method, args);
        }

        /**
         * 同步调用返回时文件已被读尽，但异步调用会在传输层读取请求体之前就返回 future。
         * 若在返回时关闭文件，上传拿到的将是已关闭的流，因此异步调用在完成时才关闭。
         * 同一个钩子也是异步 AK 过期失败唯一可见的位置：它让 future 完成，而不是让异常
         * 穿过代理抛出。
         */
        private void completeAsync(Object result, List<FileChannelReplayableInputStream> created) {
            if (!(result instanceof CompletionStage)) {
                closeQuietly(created);
                return;
            }
            ((CompletionStage<?>) result).whenComplete((ignored, error) -> {
                closeQuietly(created);
                if (error != null) {
                    refreshOnAsyncAKExpire(error);
                }
            });
        }

        /**
         * 上报到达代理的 AK 过期错误。是否需要发起新的 KMS 调用由插件按 secret 维度的
         * 协调器决定；代理自身不做去重，否则并发失败会用在途刷新即将替换的旧凭据继续签名。
         */
        private void refreshOnAKExpire(Throwable t) {
            if (t instanceof Exception && akExpireHandler.judgeAKExpire((Exception) t)) {
                secretsManagerPlugin.refreshSecretInfoAsync(realSecretName);
            }
        }

        private void refreshOnAsyncAKExpire(Throwable error) {
            if (!(error instanceof Exception)
                    || !akExpireHandler.judgeAKExpire((Exception) error)) {
                return;
            }
            scheduleRefresh();
        }

        private void scheduleRefresh() {
            try {
                refreshExecutor.execute(() -> {
                    try {
                        secretsManagerPlugin.refreshSecretInfoAsync(realSecretName);
                    } catch (RuntimeException e) {
                        CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).warnf(
                                "Failed to refresh the secret [{}] after an asynchronous "
                                        + "AK-expiry failure", realSecretName, e);
                    }
                });
            } catch (RejectedExecutionException e) {
                // destroy() 已关停执行器，不再有请求使用刷新结果，忽略该关闭竞态。
            }
        }

        private Object invokeDelegate(Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException ite) {
                throw ite.getCause();
            }
        }

        /**
         * 以可重放的请求体重实现 SDK 的默认行为：SDK 会打开原始的 {@link FileInputStream}，
         * 其重试判定拒绝重放这种流。
         */
        private Object putObjectFromFile(Object[] args) throws Throwable {
            Object fileOrPath = args[ARG_FILE_OR_PATH];
            File file = fileOrPath instanceof Path
                    ? ((Path) fileOrPath).toFile() : (File) fileOrPath;
            OperationOptions options = args.length > ARG_OPTIONS
                    ? (OperationOptions) args[ARG_OPTIONS]
                    : OperationOptions.defaults();

            FileChannelReplayableInputStream body;
            try {
                body = new FileChannelReplayableInputStream(new FileInputStream(file));
            } catch (IOException e) {
                throw new OperationException(OPERATION_PUT_OBJECT, e);
            }
            try {
                PutObjectRequest request = ((PutObjectRequest) args[ARG_REQUEST]).toBuilder()
                        .body(BinaryData.fromStream(body, file.length()))
                        .build();
                return ((OSSClient) delegate).putObject(request, options);
            } finally {
                try {
                    body.closeUnderlying();
                } catch (IOException ignore) {
                    // 关闭本地文件失败不能覆盖请求结果或已抛出的异常。
                }
            }
        }
    }

    /**
     * 该代理重实现的 SDK 方法族恰好是
     * {@code putObjectFromFile(PutObjectRequest, File|Path[, OperationOptions])}。
     * 其他形状一律交给被代理对象，而不是在强制转换时失败。
     */
    private static boolean isPutObjectFromFileCall(Object[] args) {
        if (args == null || args.length < MIN_PUT_OBJECT_FROM_FILE_ARGS) {
            return false;
        }
        Object request = args[ARG_REQUEST];
        Object fileOrPath = args[ARG_FILE_OR_PATH];
        return request instanceof PutObjectRequest
                && (fileOrPath instanceof File || fileOrPath instanceof Path);
    }

    /** 创建客户端代理；该代理同时是更新器身份与关闭钩子。 */
    private interface ProxyFactory<C> {
        C create(C innerClient, String realSecretName,
                 AKExpireHandler<Exception> akExpireHandler);
    }

    /**
     * 把不可重放的文件型请求体替换为 {@link FileChannelReplayableInputStream}。
     * 识别基于公开的 {@code body()}/{@code toBuilder()} 模式，因此覆盖该 SDK 版本上的
     * 全部请求模型；任何反射失败都保持调用原样。
     */
    private static Object[] wrapFileBodies(Method method, Object[] args,
                                           List<FileChannelReplayableInputStream> created) {
        if (args == null || args.length == 0) {
            return args;
        }
        if (METHOD_PRESIGN.equals(method.getName())) {
            return args;
        }
        Object[] copy = null;
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            if (arg == null) {
                continue;
            }
            BodyAccessors acc = accessorsFor(arg.getClass());
            if (!acc.isAvailable()) {
                continue;
            }
            try {
                BinaryData body = readBody(acc, arg);
                if (body == null || body.isReplayable()) {
                    continue;
                }
                InputStream raw;
                try {
                    raw = body.toStream();
                } catch (RuntimeException e) {
                    // 请求体不可读时按包装降级处理，可见性由一次性告警保证。
                    warnWrapFailureOnce(arg.getClass(), e);
                    continue;
                }
                if (!(raw instanceof FileInputStream)) {
                    continue;
                }
                FileChannelReplayableInputStream wrapped =
                        new FileChannelReplayableInputStream((FileInputStream) raw);
                created.add(wrapped);
                Object builder = acc.toBuilder.invoke(arg);
                acc.builderBody.invoke(builder, BinaryData.fromStream(wrapped, body.getLength()));
                Object wrappedArg = acc.builderBuild.invoke(builder);
                if (copy == null) {
                    copy = args.clone();
                }
                copy[i] = wrappedArg;
            } catch (Exception e) {
                warnWrapFailureOnce(arg.getClass(), e);
            }
        }
        return copy != null ? copy : args;
    }

    /**
     * 无法包装的请求体保持不可重放，因此 AK 过期重试不会重发它。调用本身不受影响，
     * 但降级必须可见；每个请求类只告警一次，避免高频调用点刷爆日志。
     */
    private static void warnWrapFailureOnce(Class<?> requestClass, Exception cause) {
        if (WRAP_FAILURE_WARNING_LOGGED.add(requestClass)) {
            CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).warnf(
                    "Could not make the request body of [{}] replayable; an AK-expiry retry will "
                            + "not re-send this body.", requestClass.getName(), cause);
        }
    }

    private static BinaryData readBody(BodyAccessors acc, Object arg) throws Exception {
        Object value = acc.bodyGetter.invoke(arg);
        if (acc.bodyOptional) {
            return value == null ? null : (BinaryData) ((Optional<?>) value).orElse(null);
        }
        return (BinaryData) value;
    }

    /** 带请求体模型 {@code body()/toBuilder()} 模式的反射访问器。 */
    private static final class BodyAccessors {
        private Method bodyGetter;
        private boolean bodyOptional;
        private Method toBuilder;
        private Method builderBody;
        private Method builderBuild;

        boolean isAvailable() {
            return bodyGetter != null;
        }
    }

    private static final Map<Class<?>, BodyAccessors> BODY_ACCESSORS_CACHE =
            new ConcurrentHashMap<Class<?>, BodyAccessors>();

    private static BodyAccessors accessorsFor(Class<?> clazz) {
        BodyAccessors cached = BODY_ACCESSORS_CACHE.get(clazz);
        if (cached != null) {
            return cached;
        }
        BodyAccessors acc = new BodyAccessors();
        try {
            Method bodyGetter = clazz.getMethod(METHOD_BODY);
            Class<?> returnType = bodyGetter.getReturnType();
            if (BinaryData.class.equals(returnType) || Optional.class.equals(returnType)) {
                Method toBuilder = clazz.getMethod(METHOD_TO_BUILDER);
                Class<?> builderClass = toBuilder.getReturnType();
                Method builderBody = builderClass.getMethod(METHOD_BODY, BinaryData.class);
                Method builderBuild = builderClass.getMethod(METHOD_BUILD);
                acc.bodyOptional = Optional.class.equals(returnType);
                acc.toBuilder = toBuilder;
                acc.builderBody = builderBody;
                acc.builderBuild = builderBuild;
                acc.bodyGetter = bodyGetter;
            }
        } catch (Exception e) {
            // 反射探测失败按不可包装处理：普通参数本就没有 body()/toBuilder() 模式，
            // 逐个告警会淹没日志；探测成功后的包装失败由 warnWrapFailureOnce 记录。
        }
        BODY_ACCESSORS_CACHE.put(clazz, acc);
        return acc;
    }

    private static void closeQuietly(List<FileChannelReplayableInputStream> streams) {
        for (FileChannelReplayableInputStream s : streams) {
            try {
                s.closeUnderlying();
            } catch (IOException ignore) {
                // 尽力关闭；失败不影响请求结果，也不能覆盖正在传播的异常。
            }
        }
    }
}