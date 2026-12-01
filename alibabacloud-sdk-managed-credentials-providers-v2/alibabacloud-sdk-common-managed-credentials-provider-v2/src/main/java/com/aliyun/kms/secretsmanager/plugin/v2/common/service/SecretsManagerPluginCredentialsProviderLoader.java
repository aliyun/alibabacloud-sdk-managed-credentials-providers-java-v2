package com.aliyun.kms.secretsmanager.plugin.v2.common.service;

import com.aliyun.kms.secretsmanager.plugin.v2.common.model.SecretsManagerPluginCredentialsProvider;

public interface SecretsManagerPluginCredentialsProviderLoader {

    SecretsManagerPluginCredentialsProvider load();

    void setRotationInterval(long rotationInterval);

    void setDelayInterval(long delayInterval);
}
