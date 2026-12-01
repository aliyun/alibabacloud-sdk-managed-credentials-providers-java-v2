package com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal;

import com.aliyun.kms.secretsmanager.plugin.v2.common.SecretsManagerPluginCredentialUpdater;
import com.aliyun.kms.secretsmanager.plugin.v2.common.auth.SecretsManagerPluginCredentials;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.CredentialsUtils;
import com.aliyun.sdk.service.oss2.credentials.Credentials;
import com.aliyuncs.kms.secretsmanager.client.v2.model.SecretInfo;

import java.io.IOException;

/**
 * 接收轮换后的 secret 并更新凭据提供器。
 *
 * <p>{@link #getClient()} 返回调用方持有的代理对象，{@link #close()} 关闭内部客户端，
 * 因此身份判断能匹配且不会递归。</p>
 *
 * <p><b>内部实现，不属于对外 API</b>：由插件在构建客户端时创建，随时可能调整。</p>
 */
public class OssV2PluginCredentialUpdater<T> implements SecretsManagerPluginCredentialUpdater<T> {

    private final T clientIdentity;
    private final AutoCloseable client;
    private final OssV2PluginCredentialsProvider provider;

    public OssV2PluginCredentialUpdater(T clientIdentity, AutoCloseable client,
                                        OssV2PluginCredentialsProvider provider) {
        this.clientIdentity = clientIdentity;
        this.client = client;
        this.provider = provider;
    }

    /**
     * 向后兼容的构造形式：身份对象同时也是待关闭对象。
     */
    public OssV2PluginCredentialUpdater(T client, OssV2PluginCredentialsProvider provider) {
        this(client, (AutoCloseable) client, provider);
    }

    @Override
    public T getClient() {
        return clientIdentity;
    }

    @Override
    public void updateCredential(SecretInfo secretInfo) {
        SecretsManagerPluginCredentials credentials = CredentialsUtils.generateCredentialsBySecret(secretInfo.getSecretValue());
        this.provider.setCredentials(new Credentials(credentials.getAccessKeyId(), credentials.getAccessKeySecret()));
    }

    @Override
    public void close() throws IOException {
        if (this.client != null) {
            try {
                this.client.close();
            } catch (Exception e) {
                throw new IOException(e);
            }
        }
    }
}