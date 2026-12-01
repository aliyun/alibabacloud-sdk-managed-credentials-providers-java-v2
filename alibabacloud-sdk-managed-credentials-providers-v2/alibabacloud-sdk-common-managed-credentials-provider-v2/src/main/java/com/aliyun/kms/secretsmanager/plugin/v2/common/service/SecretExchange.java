package com.aliyun.kms.secretsmanager.plugin.v2.common.service;

public interface SecretExchange {

    /**
     * 按用户 secret 名称换取实际 secret 名称
     *
     * @param userSecretName 用户传入的 secret 名称
     * @return 实际 secret 名称
     */
    default String exchangeSecretName(String userSecretName) {
        return userSecretName;
    }
}
