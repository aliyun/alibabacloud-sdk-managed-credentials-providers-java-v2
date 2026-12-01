package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.OSSAsyncClientBuilder;
import com.aliyuncs.kms.secretsmanager.client.v2.exception.CacheSecretException;

/**
 * OSS v2 异步客户端的托管凭据入口。
 *
 * <p>与原生 OSS v2 的 {@code OSSAsyncClient.newBuilder()} 用法一致。</p>
 */
public final class ProxyOSSV2AsyncClient {

    private ProxyOSSV2AsyncClient() {
    }

    /** 创建托管凭据异步客户端的构建器。 */
    public static ProxyOSSV2AsyncClientBuilder newBuilder() {
        return new ProxyOSSV2AsyncClientBuilder();
    }

    /**
     * 托管凭据 OSS v2 异步客户端的构建器。
     *
     * <p>原生配置项透传给 {@link OSSAsyncClientBuilder}。不允许传入
     * {@code credentialsProvider}，凭据提供器由插件注入。</p>
     */
    public static class ProxyOSSV2AsyncClientBuilder
            extends AbstractProxyOSSV2ClientBuilder<ProxyOSSV2AsyncClientBuilder, OSSAsyncClient> {

        private OSSAsyncClientBuilder delegate;

        /** 使用已配置的选项与托管凭据构建客户端。 */
        @Override
        public OSSAsyncClient build() {
            try {
                return SecretsManagerOssV2PluginManager.getOssV2AsyncClient(
                        delegate(), requireSecretName(), retryer(), retryMaxAttempts(),
                        akExpireHandler());
            } catch (CacheSecretException e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        protected OSSAsyncClientBuilder delegate() {
            if (delegate == null) {
                delegate = OSSAsyncClient.newBuilder();
            }
            return delegate;
        }

        @Override
        protected ProxyOSSV2AsyncClientBuilder self() {
            return this;
        }
    }
}