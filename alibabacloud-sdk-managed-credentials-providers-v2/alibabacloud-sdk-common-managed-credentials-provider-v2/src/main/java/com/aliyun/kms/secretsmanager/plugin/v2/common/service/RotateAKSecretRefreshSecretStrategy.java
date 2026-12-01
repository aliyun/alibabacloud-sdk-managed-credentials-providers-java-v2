package com.aliyun.kms.secretsmanager.plugin.v2.common.service;

import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.Constants;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.DateUtils;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.StringUtils;
import com.aliyuncs.kms.secretsmanager.client.v2.exception.CacheSecretException;
import com.aliyuncs.kms.secretsmanager.client.v2.model.CacheSecretInfo;
import com.aliyuncs.kms.secretsmanager.client.v2.model.SecretInfo;
import com.aliyuncs.kms.secretsmanager.client.v2.service.RefreshSecretStrategy;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;

public class RotateAKSecretRefreshSecretStrategy implements RefreshSecretStrategy {

    /**
     * 默认轮转间隔
     */
    private static final long DEFAULT_ROTATION_INTERVAL = TimeUnit.HOURS.toMillis(6);

    /**
     * 默认延时轮转间隔
     */
    private static final long DEFAULT_DELAY_INTERVAL = TimeUnit.MINUTES.toMillis(5);

    /**
     * 默认随机扰动范围
     */
    private static final int DEFAULT_RANDOM_DISTURBANCE_RANGE = (int) TimeUnit.MINUTES.toMillis(5);

    /** 轮转间隔配置值中的秒单位后缀。 */
    private static final String SECONDS_SUFFIX = "s";

    /**
     * Gson 实例
     */
    private static final Gson gson = new Gson();

    private long rotationInterval;
    private long delayInterval;
    private long randomDisturbance;

    public RotateAKSecretRefreshSecretStrategy() {
        this(DEFAULT_ROTATION_INTERVAL, DEFAULT_DELAY_INTERVAL);
    }

    public RotateAKSecretRefreshSecretStrategy(long rotationInterval, long delayInterval) {
        if (rotationInterval > 0) {
            this.rotationInterval = rotationInterval;
        } else {
            this.rotationInterval = DEFAULT_ROTATION_INTERVAL;
        }
        if (delayInterval > 0) {
            this.delayInterval = delayInterval;
        } else {
            this.delayInterval = DEFAULT_DELAY_INTERVAL;
        }
        this.randomDisturbance = new Random().nextInt(DEFAULT_RANDOM_DISTURBANCE_RANGE);
    }

    @Override
    public void init() throws CacheSecretException {
    }

    @Override
    public long getNextExecuteTime(String secretName, long ttl, long offsetTimestamp) {
        long now = System.currentTimeMillis();
        if (ttl + offsetTimestamp > now) {
            return ttl + offsetTimestamp + randomDisturbance;
        } else {
            return now + ttl + randomDisturbance;
        }
    }

    @Override
    public long parseNextExecuteTime(CacheSecretInfo cacheSecretInfo) {
        SecretInfo secretInfo = cacheSecretInfo.getSecretInfo();
        long nextRotationDate = parseNextRotationDate(secretInfo);
        long now = System.currentTimeMillis();
        if (nextRotationDate >= now + rotationInterval + randomDisturbance || nextRotationDate <= now) {
            return now + rotationInterval + randomDisturbance;
        } else {
            return nextRotationDate + delayInterval + randomDisturbance;
        }
    }

    @Override
    public long parseTTL(SecretInfo secretInfo) {
        if (!StringUtils.isEmpty(secretInfo.getSecretType()) && Constants.RAM_CREDENTIALS_SECRET_TYPE.equalsIgnoreCase(secretInfo.getSecretType())) {
            String extendedConfig = secretInfo.getExtendedConfig();
            if (extendedConfig != null) {
                Map<String, String> map = gson.fromJson(extendedConfig, Map.class);
                String secretSubType = map.getOrDefault(Constants.EXTENDED_CONFIG_PROPERTY_SECRET_SUB_TYPE, "");
                if (Constants.RAM_USER_ACCESS_KEY_SECRET_SUB_TYPE.equals(secretSubType)) {
                    String rotationInterval = secretInfo.getRotationInterval();
                    if (StringUtils.isEmpty(rotationInterval)) {
                        return this.rotationInterval + randomDisturbance;
                    }
                    return TimeUnit.SECONDS.toMillis(Long.parseLong(rotationInterval.replace(SECONDS_SUFFIX, ""))) + randomDisturbance;
                }
            }
        }
        JsonObject json = gson.fromJson(secretInfo.getSecretValue(), JsonObject.class);
        if (json.get(Constants.PROPERTY_NAME_KEY_REFRESH_INTERVAL) == null) {
            return -1;
        }
        return TimeUnit.SECONDS.toMillis(json.getAsJsonPrimitive(Constants.PROPERTY_NAME_KEY_REFRESH_INTERVAL).getAsLong()) + randomDisturbance;


    }

    private long parseNextRotationDate(SecretInfo secretInfo) {
        String nextRotationDate = secretInfo.getNextRotationDate();
        if (StringUtils.isEmpty(nextRotationDate)) {
            JsonObject json = new Gson().fromJson(secretInfo.getSecretValue(), JsonObject.class);
            if (json.get(Constants.PROPERTY_NAME_KEY_SCHEDULE_ROTATE_TIMESTAMP) == null) {
                return -1;
            }
            return TimeUnit.SECONDS.toMillis(json.getAsJsonPrimitive(Constants.PROPERTY_NAME_KEY_SCHEDULE_ROTATE_TIMESTAMP).getAsLong());
        }
        return DateUtils.parseDate(nextRotationDate, DateUtils.TIMEZONE_DATE_PATTERN);
    }

    @Override
    public void close() throws IOException {
    }
}
