package com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal;

import com.aliyun.sdk.service.oss2.credentials.Credentials;
import com.aliyun.sdk.service.oss2.credentials.CredentialsProvider;

/**
 * OSS v2 SDK 的可变凭据提供器。
 * 运行期可通过 {@link #setCredentials(Credentials)} 更新底层凭据，
 * 无需重启客户端即可完成后台凭据轮换。
 *
 * <p>刷新由插件按 secret 维度的协调器合并，本类只持有当前快照。</p>
 *
 * <p><b>内部实现，不属于对外 API</b>：由插件在构建客户端时创建，随时可能调整。</p>
 */
public class OssV2PluginCredentialsProvider implements CredentialsProvider {

    private volatile Credentials credentials;

    public OssV2PluginCredentialsProvider(Credentials credentials) {
        this.credentials = credentials;
    }

    @Override
    public Credentials getCredentials() {
        return this.credentials;
    }

    public void setCredentials(Credentials credentials) {
        this.credentials = credentials;
    }
}