package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.v2.common.AKExpireHandler;
import com.aliyun.sdk.service.oss2.BaseClientBuilder;
import com.aliyun.sdk.service.oss2.credentials.CredentialsProvider;
import com.aliyun.sdk.service.oss2.retry.Retryer;
import com.aliyun.sdk.service.oss2.signer.Signer;
import com.aliyun.sdk.service.oss2.transport.HttpClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

/**
 * 托管凭据入口构建器共用的流式接口。
 *
 * <p>原生 OSS v2 构建器的每项选项都转发给 {@link #delegate()} 返回的 SDK 构建器。
 * {@code credentialsProvider} 被拒绝，因为插件会注入自己的凭据提供器；{@code retryer}
 * 只保存而不转发，因为它会在构建时被组合进插件的 AK 过期重试器。</p>
 *
 * <p>具体子类只在所包装的 SDK 构建器与所构建的客户端上不同
 * （{@link ProxyOSSV2AsyncClient.ProxyOSSV2AsyncClientBuilder}、
 * {@link ProxyOSSV2DualClient.ProxyOSSV2DualClientBuilder}）。</p>
 */
abstract class AbstractProxyOSSV2ClientBuilder<
        B extends AbstractProxyOSSV2ClientBuilder<B, T>, T>
        implements BaseClientBuilder<B, T> {

    private String secretName;

    private Retryer retryer;

    private Integer retryMaxAttempts;

    private AKExpireHandler<Exception> akExpireHandler;

    protected abstract BaseClientBuilder<?, T> delegate();

    protected abstract B self();

    /** 从 KMS Secrets Manager 解析的 secret 名称；{@code build()} 要求必填。 */
    public B secretName(String secretName) {
        this.secretName = secretName;
        return self();
    }

    /**
     * 替换内置的 AK 过期判定器。传入 {@code null} 时沿用
     * {@link OssV2PluginAKExpireHandler}，它可识别 {@code InvalidAccessKeyId} 以及 HEAD
     * 请求返回的不含响应体的 403。
     */
    public B akExpireHandler(AKExpireHandler<Exception> akExpireHandler) {
        this.akExpireHandler = akExpireHandler;
        return self();
    }

    Retryer retryer() {
        return retryer;
    }

    Integer retryMaxAttempts() {
        return retryMaxAttempts;
    }

    AKExpireHandler<Exception> akExpireHandler() {
        return akExpireHandler;
    }

    String requireSecretName() {
        if (secretName == null || secretName.isEmpty()) {
            throw new IllegalArgumentException("Missing parameter secretName");
        }
        return secretName;
    }

    /** 拒绝该选项：凭据由插件注入。 */
    @Override
    public B credentialsProvider(CredentialsProvider credentialsProvider) {
        throw new UnsupportedOperationException(
                "Credentials are managed by the plugin; use secretName(String) instead");
    }

    @Override
    public B region(String region) {
        delegate().region(region);
        return self();
    }

    @Override
    public B endpoint(String endpoint) {
        delegate().endpoint(endpoint);
        return self();
    }

    @Override
    public B signer(Signer signer) {
        delegate().signer(signer);
        return self();
    }

    @Override
    public B retryMaxAttempts(Integer retryMaxAttempts) {
        this.retryMaxAttempts = retryMaxAttempts;
        delegate().retryMaxAttempts(retryMaxAttempts);
        return self();
    }

    /**
     * 该重试器会被组合进插件的 AK 过期重试器，而不是原样转发。
     *
     * <p>AK 过期分支由插件保留所有权：它负责刷新 secret，并且只在凭据发生变化时才允许重试。
     * 其余错误由该重试器分类并退避，其 {@code maxAttempts()} 同时限制操作的总尝试次数。
     * 与 {@link #retryMaxAttempts(Integer)} 互斥。</p>
     */
    @Override
    public B retryer(Retryer retryer) {
        this.retryer = retryer;
        return self();
    }

    @Override
    public B signatureVersion(String signatureVersion) {
        delegate().signatureVersion(signatureVersion);
        return self();
    }

    @Override
    public B disableSsl(Boolean disableSsl) {
        delegate().disableSsl(disableSsl);
        return self();
    }

    @Override
    public B useDualStackEndpoint(Boolean useDualStackEndpoint) {
        delegate().useDualStackEndpoint(useDualStackEndpoint);
        return self();
    }

    @Override
    public B useInternalEndpoint(Boolean useInternalEndpoint) {
        delegate().useInternalEndpoint(useInternalEndpoint);
        return self();
    }

    @Override
    public B useAccelerateEndpoint(Boolean useAccelerateEndpoint) {
        delegate().useAccelerateEndpoint(useAccelerateEndpoint);
        return self();
    }

    @Override
    public B useCName(Boolean useCName) {
        delegate().useCName(useCName);
        return self();
    }

    @Override
    public B usePathStyle(Boolean usePathStyle) {
        delegate().usePathStyle(usePathStyle);
        return self();
    }

    @Override
    public B useVirtualHostedAlias(Boolean useVirtualHostedAlias) {
        delegate().useVirtualHostedAlias(useVirtualHostedAlias);
        return self();
    }

    @Override
    public B httpClient(HttpClient httpClient) {
        delegate().httpClient(httpClient);
        return self();
    }

    @Override
    public B additionalHeaders(List<String> additionalHeaders) {
        delegate().additionalHeaders(additionalHeaders);
        return self();
    }

    @Override
    public B defaultRequestHeaders(Map<String, String> defaultRequestHeaders) {
        delegate().defaultRequestHeaders(defaultRequestHeaders);
        return self();
    }

    @Override
    public B userAgent(String userAgent) {
        delegate().userAgent(userAgent);
        return self();
    }

    @Override
    public B connectTimeout(Duration connectTimeout) {
        delegate().connectTimeout(connectTimeout);
        return self();
    }

    @Override
    public B readWriteTimeout(Duration readWriteTimeout) {
        delegate().readWriteTimeout(readWriteTimeout);
        return self();
    }

    @Override
    public B insecureSkipVerify(boolean insecureSkipVerify) {
        delegate().insecureSkipVerify(insecureSkipVerify);
        return self();
    }

    @Override
    public B enabledRedirect(boolean enabledRedirect) {
        delegate().enabledRedirect(enabledRedirect);
        return self();
    }

    @Override
    public B proxyHost(String proxyHost) {
        delegate().proxyHost(proxyHost);
        return self();
    }

    @Override
    public B proxyFromEnvironment(boolean proxyFromEnvironment) {
        delegate().proxyFromEnvironment(proxyFromEnvironment);
        return self();
    }

    @Override
    public B disableUploadCRC64Check(boolean disableUploadCRC64Check) {
        delegate().disableUploadCRC64Check(disableUploadCRC64Check);
        return self();
    }

    @Override
    public B accountId(String accountId) {
        delegate().accountId(accountId);
        return self();
    }

    @Override
    public B scheduledExecutorService(ScheduledExecutorService scheduledExecutorService) {
        delegate().scheduledExecutorService(scheduledExecutorService);
        return self();
    }
}