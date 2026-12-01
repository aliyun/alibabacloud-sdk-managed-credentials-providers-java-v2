package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.SecretsManagerOssV2Plugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AKExpireHandler;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPlugin;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPluginsManager;
import com.aliyun.kms.secretsmanager.plugin.v2.common.service.DefaultSecretsManagerPluginCredentialsProviderLoader;
import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.OSSAsyncClientBuilder;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.aliyun.sdk.service.oss2.OSSDualClient;
import com.aliyun.sdk.service.oss2.OSSDualClientBuilder;
import com.aliyun.sdk.service.oss2.retry.Retryer;
import com.aliyuncs.kms.secretsmanager.client.v2.exception.CacheSecretException;

import java.io.IOException;

/**
 * {@link SecretsManagerOssV2Plugin} 的单例管理器，使用双重检查锁定实现线程安全的懒加载。
 */
public class SecretsManagerOssV2PluginManager {

    private static volatile SecretsManagerOssV2Plugin ossV2Plugin;

    /** 基于已配置的原生构建器构建客户端（供 {@link ProxyOSSV2Client.ProxyOSSV2ClientBuilder} 使用）。 */
    public static OSSClient getOssV2Client(OSSClientBuilder builder, String secretName) throws CacheSecretException {
        return getOssV2Client(builder, secretName, null);
    }

    public static OSSClient getOssV2Client(OSSClientBuilder builder, String secretName,
                                           AKExpireHandler<Exception> akExpireHandler)
            throws CacheSecretException {
        initSecretsManagerPlugin();
        return ossV2Plugin.getOssV2Client(builder, secretName, akExpireHandler);
    }

    /** 同上，并组合调用方的重试器与最大尝试次数。 */
    public static OSSClient getOssV2Client(OSSClientBuilder builder, String secretName,
                                           Retryer retryer, Integer retryMaxAttempts)
            throws CacheSecretException {
        return getOssV2Client(builder, secretName, retryer, retryMaxAttempts, null);
    }

    public static OSSClient getOssV2Client(OSSClientBuilder builder, String secretName,
                                           Retryer retryer, Integer retryMaxAttempts,
                                           AKExpireHandler<Exception> akExpireHandler)
            throws CacheSecretException {
        initSecretsManagerPlugin();
        return ossV2Plugin.getOssV2Client(builder, secretName, retryer, retryMaxAttempts,
                akExpireHandler);
    }

    /** 基于已配置的原生异步构建器构建客户端（与同步重载对称）。 */
    public static OSSAsyncClient getOssV2AsyncClient(OSSAsyncClientBuilder builder, String secretName)
            throws CacheSecretException {
        return getOssV2AsyncClient(builder, secretName, null);
    }

    public static OSSAsyncClient getOssV2AsyncClient(OSSAsyncClientBuilder builder, String secretName,
                                                     AKExpireHandler<Exception> akExpireHandler)
            throws CacheSecretException {
        initSecretsManagerPlugin();
        return ossV2Plugin.getOssV2AsyncClient(builder, secretName, akExpireHandler);
    }

    /** 同上，并组合调用方的重试器与最大尝试次数。 */
    public static OSSAsyncClient getOssV2AsyncClient(OSSAsyncClientBuilder builder, String secretName,
                                                     Retryer retryer, Integer retryMaxAttempts)
            throws CacheSecretException {
        return getOssV2AsyncClient(builder, secretName, retryer, retryMaxAttempts, null);
    }

    public static OSSAsyncClient getOssV2AsyncClient(OSSAsyncClientBuilder builder, String secretName,
                                                     Retryer retryer, Integer retryMaxAttempts,
                                                     AKExpireHandler<Exception> akExpireHandler)
            throws CacheSecretException {
        initSecretsManagerPlugin();
        return ossV2Plugin.getOssV2AsyncClient(builder, secretName, retryer, retryMaxAttempts,
                akExpireHandler);
    }

    public static OSSDualClient getOssV2DualClient(OSSDualClientBuilder builder, String secretName,
                                                   Retryer retryer, Integer retryMaxAttempts,
                                                   AKExpireHandler<Exception> akExpireHandler)
            throws CacheSecretException {
        initSecretsManagerPlugin();
        return ossV2Plugin.getOssV2DualClient(builder, secretName, retryer, retryMaxAttempts,
                akExpireHandler);
    }

    /**
     * 双栈客户端实现了 {@link OSSClient}，因此通过本方法关闭。
     */
    public static void closeOssV2Client(OSSClient ossClient, String secretName) throws IOException {
        initSecretsManagerPlugin();
        ossV2Plugin.closeOssV2Client(ossClient, secretName);
    }

    public static void closeOssV2AsyncClient(OSSAsyncClient ossClient, String secretName) throws IOException {
        initSecretsManagerPlugin();
        ossV2Plugin.closeOssV2AsyncClient(ossClient, secretName);
    }

    /**
     * 关闭本插件创建的全部 OSS 客户端，并停止插件的刷新执行器。
     *
     * <p>作用域是当前插件而非进程：不释放进程级共享的 Secrets Manager 缓存与监控资源，
     * 也不结束进程；进程级资源由 {@link AliyunSDKSecretsManagerPluginsManager#shutdown()}
     * 释放。调用后不应继续通过本管理器创建客户端。</p>
     */
    public static void destroy() throws IOException {
        if (ossV2Plugin != null) {
            ossV2Plugin.destroy();
        }
    }

    private static void initSecretsManagerPlugin() {
        if (ossV2Plugin == null) {
            synchronized (SecretsManagerOssV2PluginManager.class) {
                if (ossV2Plugin == null) {
                    try {
                        AliyunSDKSecretsManagerPluginsManager.init(
                                new DefaultSecretsManagerPluginCredentialsProviderLoader());
                        AliyunSDKSecretsManagerPlugin secretsManagerPlugin =
                                AliyunSDKSecretsManagerPluginsManager.getSecretsManagerPlugin();
                        ossV2Plugin = new SecretsManagerOssV2Plugin(secretsManagerPlugin);
                    } catch (CacheSecretException e) {
                        throw new RuntimeException(e);
                    }
                }
            }
        }
    }
}