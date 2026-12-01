package com.aliyun.kms.secretsmanager.plugin.v2.common.service;

import com.aliyun.kms.secretsmanager.plugin.v2.common.SecretsManagerPluginCredentialUpdater;
import com.aliyun.kms.secretsmanager.plugin.v2.common.model.MonitorMessageInfo;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.MonitorMessageUtils;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.Constants;
import com.aliyun.tea.TeaException;
import com.aliyuncs.kms.secretsmanager.client.v2.cache.SecretCacheHook;
import com.aliyuncs.kms.secretsmanager.client.v2.model.CacheSecretInfo;
import com.aliyuncs.kms.secretsmanager.client.v2.model.SecretInfo;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CacheClientConstant;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CommonLogger;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class SecretsManagerPluginCacheHook implements SecretCacheHook {
    /**
     * secret 名称到插件更新器列表的映射
     */
    private Map<String, List<SecretsManagerPluginCredentialUpdater>> secretsManagerPluginUpdaterMap;
    /**
     * 缓存 secret 的版本阶段
     */
    private String stage = Constants.KMS_SECRET_CURRENT_STAGE_VERSION;

    private BlockingQueue<MonitorMessageInfo> blockingQueue;
    private SecretRecoveryStrategy secretRecoveryStrategy;

    public SecretsManagerPluginCacheHook(BlockingQueue<MonitorMessageInfo> blockingQueue, SecretRecoveryStrategy secretRecoveryStrategy) {
        this.blockingQueue = blockingQueue;
        this.secretRecoveryStrategy = secretRecoveryStrategy;
    }

    @Override
    public void init() {
        // 读（put/close 遍历）与写（register）可并发：用 ConcurrentHashMap 保证
        // 结构安全，并让 register 与 close 共用同一把锁（即 map 本身），避免两处
        // 各自 synchronized 不同对象导致的遍历/写入竞争。
        secretsManagerPluginUpdaterMap = new ConcurrentHashMap<>();
    }

    @Override
    public CacheSecretInfo put(SecretInfo secretInfo) {
        String secretName = secretInfo.getSecretName();
        List<SecretsManagerPluginCredentialUpdater> updaterList = secretsManagerPluginUpdaterMap.get(secretName);
        if (updaterList != null) {
            for (SecretsManagerPluginCredentialUpdater updater : updaterList) {
                try {
                    updater.updateCredential(secretInfo);
                    CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).infof("The secret named [{}] versionId:[{}] update credential success", secretName, secretInfo.getVersionId());
                } catch (Throwable e) {
                    CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).errorf("The secret named [{}] versionId:[{}] update credential error", secretName, secretInfo.getVersionId(), e);
                    MonitorMessageUtils.addMessage(this.blockingQueue, new MonitorMessageInfo(Constants.UPDATE_CREDENTIAL_ACTION, secretName, null, e.getMessage(), true));
                }
            }
        }
        return new CacheSecretInfo(secretInfo, stage, System.currentTimeMillis());
    }

    @Override
    public SecretInfo get(CacheSecretInfo cacheSecretInfo) {
        return cacheSecretInfo.getSecretInfo();
    }

    @Override
    public SecretInfo recoveryGetSecret(String secretName) throws TeaException {
        SecretInfo secretInfo = this.secretRecoveryStrategy.recoveryGetSecret(secretName);
        if (secretInfo != null) {
            MonitorMessageUtils.addMessage(this.blockingQueue, new MonitorMessageInfo(Constants.RECOVERY_GET_SECRET_ACTION, secretName, null, String.format("The secret named [%s] recovery success", secretName), true));
            return secretInfo;
        }
        MonitorMessageUtils.addMessage(this.blockingQueue, new MonitorMessageInfo(Constants.RECOVERY_GET_SECRET_ACTION, secretName, null, String.format("The secret named [%s] recovery fail", secretName), true));
        return null;
    }

    public void registerSecretsManagerPluginUpdater(String secretName, SecretsManagerPluginCredentialUpdater secretsManagerPluginUpdater) {
        List<SecretsManagerPluginCredentialUpdater> updaterList = secretsManagerPluginUpdaterMap.get(secretName);
        if (updaterList == null) {
            synchronized (secretsManagerPluginUpdaterMap) {
                updaterList = secretsManagerPluginUpdaterMap.get(secretName);
                if (updaterList == null) {
                    secretsManagerPluginUpdaterMap.put(secretName, new CopyOnWriteArrayList<>());
                }
            }
            updaterList = secretsManagerPluginUpdaterMap.get(secretName);
        }
        updaterList.add(secretsManagerPluginUpdater);
    }

    public void closeSecretsManagerPluginUpdaterAndClient(String secretName, Object client) throws IOException {
        List<SecretsManagerPluginCredentialUpdater> updaterList = secretsManagerPluginUpdaterMap.get(secretName);
        if (updaterList == null) {
            return;
        }
        List<Exception> errors = new ArrayList<>();
        for (SecretsManagerPluginCredentialUpdater updater : updaterList) {
            if (updater.getClient() == client) {
                try {
                    updater.close();
                } catch (Exception e) {
                    errors.add(e);
                }
                updaterList.remove(updater);
            }
        }
        if (!errors.isEmpty()) {
            IOException io = new IOException("close failed for " + errors.size() + " updater(s)");
            errors.forEach(io::addSuppressed);
            throw io;
        }
    }

    public void closeSecretsManagerPluginUpdaterAndClient(Set<Class<? extends SecretsManagerPluginCredentialUpdater>> updaterClasses) throws IOException {
        List<Exception> errors = new ArrayList<>();
        for (List<SecretsManagerPluginCredentialUpdater> credentialUpdaters : secretsManagerPluginUpdaterMap.values()) {
            for (SecretsManagerPluginCredentialUpdater credentialUpdater : credentialUpdaters) {
                if (updaterClasses.contains(credentialUpdater.getClass())) {
                    try {
                        credentialUpdater.close();
                    } catch (Exception e) {
                        errors.add(e);
                    }
                    credentialUpdaters.remove(credentialUpdater);
                }
            }
        }
        if (!errors.isEmpty()) {
            IOException io = new IOException("close failed for " + errors.size() + " updater(s)");
            errors.forEach(io::addSuppressed);
            throw io;
        }
    }

    @Override
    public void close() throws IOException {
        // 与 registerSecretsManagerPluginUpdater 共用 map 这一把锁，关闭期间不允许
        // 新注册落地，避免登记表在遍历结束后又长出未被关闭的 updater。
        synchronized (secretsManagerPluginUpdaterMap) {
            if (secretsManagerPluginUpdaterMap.size() > 0) {
                List<Exception> errors = new ArrayList<>();
                for (List<SecretsManagerPluginCredentialUpdater> credentialUpdaters : secretsManagerPluginUpdaterMap.values()) {
                    for (SecretsManagerPluginCredentialUpdater credentialUpdater : credentialUpdaters) {
                        try {
                            credentialUpdater.close();
                        } catch (Exception e) {
                            errors.add(e);
                        }
                        credentialUpdaters.remove(credentialUpdater);
                    }
                }
                secretsManagerPluginUpdaterMap.clear();
                if (!errors.isEmpty()) {
                    IOException io = new IOException("close failed for " + errors.size() + " updater(s)");
                    errors.forEach(io::addSuppressed);
                    throw io;
                }
            }
        }
    }
}
