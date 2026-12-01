package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.sdk.service.oss2.OSSDualClient;
import com.aliyun.sdk.service.oss2.OSSDualClientBuilder;
import com.aliyuncs.kms.secretsmanager.client.v2.exception.CacheSecretException;

/**
 * OSS v2 双栈（同步 + 异步）客户端的托管凭据入口。
 *
 * <p>与原生 OSS v2 的 {@code OSSDualClient.newBuilder()} 用法一致。</p>
 */
public final class ProxyOSSV2DualClient {

    private ProxyOSSV2DualClient() {
    }

    /** 创建托管凭据双栈（同步 + 异步）客户端的构建器。 */
    public static ProxyOSSV2DualClientBuilder newBuilder() {
        return new ProxyOSSV2DualClientBuilder();
    }

    /**
     * 托管凭据 OSS v2 双栈（同步 + 异步）客户端的构建器。
     *
     * <p>原生配置项透传给 {@link OSSDualClientBuilder}。不允许传入
     * {@code credentialsProvider}，凭据提供器由插件注入。</p>
     */
    public static class ProxyOSSV2DualClientBuilder
            extends AbstractProxyOSSV2ClientBuilder<ProxyOSSV2DualClientBuilder, OSSDualClient> {

        private OSSDualClientBuilder delegate;

        /** 使用已配置的选项与托管凭据构建客户端。 */
        @Override
        public OSSDualClient build() {
            try {
                return SecretsManagerOssV2PluginManager.getOssV2DualClient(
                        delegate(), requireSecretName(), retryer(), retryMaxAttempts(),
                        akExpireHandler());
            } catch (CacheSecretException e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        protected OSSDualClientBuilder delegate() {
            if (delegate == null) {
                delegate = OSSDualClient.newBuilder();
            }
            return delegate;
        }

        @Override
        protected ProxyOSSV2DualClientBuilder self() {
            return this;
        }
    }
}