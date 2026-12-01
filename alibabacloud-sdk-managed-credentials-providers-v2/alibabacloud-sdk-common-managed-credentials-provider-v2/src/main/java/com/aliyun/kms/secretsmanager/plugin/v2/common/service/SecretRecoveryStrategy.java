package com.aliyun.kms.secretsmanager.plugin.v2.common.service;

import com.aliyun.tea.TeaException;
import com.aliyuncs.kms.secretsmanager.client.v2.model.SecretInfo;

public interface SecretRecoveryStrategy {

    default SecretInfo recoveryGetSecret(String secretName) throws TeaException {
        return null;
    }
}
