package com.aliyun.kms.secretsmanager.plugin.v2.common.auth;

public interface CloudCredentials {

    /**
     * 获取访问密钥 ID
     * @return 访问密钥 ID
     */
    String getAccessKeyId();

    /**
     * 获取访问密钥 Secret
     * @return 访问密钥 Secret
     */
    String getAccessKeySecret();
}
