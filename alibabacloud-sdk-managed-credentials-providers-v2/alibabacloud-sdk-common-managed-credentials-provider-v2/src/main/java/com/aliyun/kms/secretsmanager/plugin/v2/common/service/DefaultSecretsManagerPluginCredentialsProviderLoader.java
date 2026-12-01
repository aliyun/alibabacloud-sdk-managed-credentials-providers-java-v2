package com.aliyun.kms.secretsmanager.plugin.v2.common.service;

import com.aliyun.credentials.provider.AlibabaCloudCredentialsProvider;
import com.aliyun.kms.secretsmanager.plugin.v2.common.model.SecretsManagerPluginCredentialsProvider;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.ConfigLoader;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.Constants;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.StringUtils;
import com.aliyuncs.kms.secretsmanager.client.v2.model.CredentialsProperties;
import com.aliyuncs.kms.secretsmanager.client.v2.mauth.config.AuthConfig;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CredentialsPropertiesUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

public class DefaultSecretsManagerPluginCredentialsProviderLoader implements SecretsManagerPluginCredentialsProviderLoader {

    private SecretsManagerPluginCredentialsProvider secretsManagerPluginCredentialsProvider;


    public DefaultSecretsManagerPluginCredentialsProviderLoader() {
        this.secretsManagerPluginCredentialsProvider = new SecretsManagerPluginCredentialsProvider();
    }

    public DefaultSecretsManagerPluginCredentialsProviderLoader(SecretsManagerPluginCredentialsProvider secretsManagerPluginCredentialsProvider) {
        this.secretsManagerPluginCredentialsProvider = secretsManagerPluginCredentialsProvider;
    }

    @Override
    public SecretsManagerPluginCredentialsProvider load() {
        String configName = ConfigLoader.getConfigName();
        if (StringUtils.isEmpty(configName)) {
            configName = Constants.DEFAULT_CREDENTIAL_PROPERTIES_FILE_NAME;
        }
        CredentialsProperties credentialsProperties = CredentialsPropertiesUtils.loadCredentialsProperties(configName);
        long monitorPeriodMilliseconds;
        long monitorCustomerMilliseconds;
        if (credentialsProperties != null) {
            monitorPeriodMilliseconds = Long.parseLong(String.valueOf(credentialsProperties.getSourceProperties().getOrDefault(Constants.PROPERTIES_MONITOR_PERIOD_MILLISECONDS_KEY, 0)));
            monitorCustomerMilliseconds = Long.parseLong(String.valueOf(credentialsProperties.getSourceProperties().getOrDefault(Constants.PROPERTIES_MONITOR_CUSTOMER_MILLISECONDS_KEY, 0)));
            if (this.secretsManagerPluginCredentialsProvider.getRotationInterval() == null) {
                this.secretsManagerPluginCredentialsProvider.setRotationInterval(Long.parseLong(String.valueOf(credentialsProperties.getSourceProperties().getOrDefault(Constants.PROPERTIES_ROTATION_INTERVAL_KEY, 0))));
            }
            if (this.secretsManagerPluginCredentialsProvider.getDelayInterval() == null) {
                this.secretsManagerPluginCredentialsProvider.setDelayInterval(Long.parseLong(String.valueOf(credentialsProperties.getSourceProperties().getOrDefault(Constants.PROPERTIES_DELAY_INTERVAL_KEY, 0))));
            }
        } else {
            throw new IllegalArgumentException("credentials properties is invalid");
        }
        AlibabaCloudCredentialsProvider credentialsProvider = credentialsProperties.getProvider();
        AuthConfig mauthConfig = credentialsProperties.getMauthConfig();
        checkCredentialsProvider(credentialsProvider, mauthConfig);
        this.secretsManagerPluginCredentialsProvider.setCredentialsProvider(credentialsProvider);
        this.secretsManagerPluginCredentialsProvider.setRegionInfoList(credentialsProperties.getRegionInfoList());
        this.secretsManagerPluginCredentialsProvider.setSecretExchange(new SecretExchange() {
        });
        this.secretsManagerPluginCredentialsProvider.setSecretRecoveryStrategy(new SecretRecoveryStrategy() {
        });
        this.secretsManagerPluginCredentialsProvider.setSecretNames(getSecretNames(credentialsProperties.getSourceProperties()));
        this.secretsManagerPluginCredentialsProvider.setRefreshableCacheSecretStoreStrategy(new MonitorMemoryCacheSecretStoreStrategy(monitorPeriodMilliseconds, monitorCustomerMilliseconds));
        this.secretsManagerPluginCredentialsProvider.setRefreshSecretStrategy(new RotateAKSecretRefreshSecretStrategy(this.secretsManagerPluginCredentialsProvider.getRotationInterval(), this.secretsManagerPluginCredentialsProvider.getDelayInterval()));
        return this.secretsManagerPluginCredentialsProvider;
    }

    private List<String> getSecretNames(Properties properties) {
        List<String> secretNameList = new ArrayList<>();
        String secretNames = properties.getProperty(Constants.PROPERTIES_SECRET_NAMES_KEY);
        if (!StringUtils.isEmpty(secretNames)) {
            for (String secretName : secretNames.split(",")) {
                if (!StringUtils.isEmpty(secretName)) {
                    secretNameList.add(secretName.trim());
                }
            }
        }
        return secretNameList;
    }

    private void checkCredentialsProvider(AlibabaCloudCredentialsProvider credentialsProvider, AuthConfig mauthConfig) {
        if (credentialsProvider == null && mauthConfig == null) {
            throw new IllegalArgumentException("credentials provider must be provided");
        }
    }

    @Override
    public void setRotationInterval(long rotationInterval) {
        this.secretsManagerPluginCredentialsProvider.setRotationInterval(rotationInterval);
    }

    @Override
    public void setDelayInterval(long delayInterval) {
        this.secretsManagerPluginCredentialsProvider.setDelayInterval(delayInterval);
    }

}