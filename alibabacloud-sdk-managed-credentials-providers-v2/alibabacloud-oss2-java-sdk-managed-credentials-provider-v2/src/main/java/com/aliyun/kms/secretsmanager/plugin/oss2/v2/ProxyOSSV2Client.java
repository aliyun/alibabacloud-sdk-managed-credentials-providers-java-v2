package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSClientBuilder;
import com.aliyuncs.kms.secretsmanager.client.v2.exception.CacheSecretException;

/**
 * OSS v2 同步客户端的托管凭据入口。
 *
 * <p>与原生 OSS v2 的 {@code OSSClient.newBuilder()} 用法一致。</p>
 */
public final class ProxyOSSV2Client {

    private ProxyOSSV2Client() {
    }

    /** 创建托管凭据同步客户端的构建器。 */
    public static ProxyOSSV2ClientBuilder newBuilder() {
        return new ProxyOSSV2ClientBuilder();
    }

    /**
     * 托管凭据 OSS v2 客户端的构建器。
     *
     * <p>原生配置项透传给 {@link OSSClientBuilder}。不允许传入
     * {@code credentialsProvider}，凭据提供器由插件注入。</p>
     */
    public static class ProxyOSSV2ClientBuilder
            extends AbstractProxyOSSV2ClientBuilder<ProxyOSSV2ClientBuilder, OSSClient> {

        private OSSClientBuilder delegate;

        /** 使用已配置的选项与托管凭据构建客户端。 */
        @Override
        public OSSClient build() {
            try {
                return SecretsManagerOssV2PluginManager.getOssV2Client(
                        delegate(), requireSecretName(), retryer(), retryMaxAttempts(),
                        akExpireHandler());
            } catch (CacheSecretException e) {
                throw new RuntimeException(e);
            }
        }

        /** 同步客户端专属选项，不属于共享构建器接口。 */
        public ProxyOSSV2ClientBuilder useApacheHttpClient4(boolean useApacheHttpClient4) {
            delegate().useApacheHttpClient4(useApacheHttpClient4);
            return this;
        }

        @Override
        protected OSSClientBuilder delegate() {
            if (delegate == null) {
                delegate = OSSClient.newBuilder();
            }
            return delegate;
        }

        @Override
        protected ProxyOSSV2ClientBuilder self() {
            return this;
        }
    }
}