package com.aliyun.kms.secretsmanager.plugin.v2.common.utils;

public interface Constants {

    String PROPERTY_NAME_KEY_ACCESS_KEY_ID = "AccessKeyId";
    String PROPERTY_NAME_KEY_ACCESS_KEY_SECRET = "AccessKeySecret";
    String PROPERTY_NAME_KEY_EXPIRE_TIMESTAMP = "ExpireTimestamp";
    String KMS_SECRET_CURRENT_STAGE_VERSION = "ACSCurrent";
    /**
     * 客户端刷新周期，单位为s
     */
    String PROPERTY_NAME_KEY_REFRESH_INTERVAL = "RefreshInterval";
    /**
     * 轮转周期，单位为s
     */
    String PROPERTY_NAME_KEY_SCHEDULE_ROTATE_TIMESTAMP = "ScheduleRotateTimestamp";
    /**
     * 重试时间间隔，单位ms
     */
    Long RETRY_INITIAL_INTERVAL_MILLS = 2000L;

    /**
     * 最大等待时间，单位ms
     */
    Long CAPACITY = 10000L;
    /**
     * 重试最大尝试次数
     */
    Long RETRY_MAX_ATTEMPTS = 6 * 3600 * 1000 / CAPACITY;

    String LOGGER_NAME = "SecretsManagerPluginCommon";

    long NOT_SUPPORT_TAMP_AK_TIMESTAMP = -1;

    /**
     * 默认令牌数
     */
    int DEFAULT_MAX_TOKEN_NUMBER = 5;

    /**
     * 监控消息队列容量。
     */
    int MONITOR_QUEUE_CAPACITY = 1000;

    long DEFAULT_RATE_LIMIT_PERIOD = 10 * 60 * 1000L;

    /**
     * 未获得刷新额度的调用者等待同一 secret 在飞刷新完成的上限，单位 ms。
     * 额度只用于限制 KMS 调用频率，并发调用者应共享本次刷新结果而不是直接失败。
     * 首次刷新包含一次 KMS 往返；高并发下实测可达约 600ms，故上界取 1s。
     */
    long REFRESH_IN_FLIGHT_WAIT_MILLIS = 1000L;

    /**
     * 刷新失败后，重试路径在窗口内直接失败的时长，单位 ms。
     * 刚失败就再打 KMS 只会放大故障，直接让请求失败更快。
     *
     * <p>成功结果**不能**这样复用：失败请求的凭据可能早于上一次刷新（例如插件刚刷新到
     * 一个已失效的值，随后 KMS 侧才恢复）。此时“最近刷新成功”并不等于“本次请求的凭据
     * 已更新”，复用会让重试继续用失效 AK。是否刷新只由在飞状态和失败窗口决定。</p>
     *
     * <p>该窗口只作用于重试路径；同步 refreshSecretInfo 是显式刷新入口，不受它影响。</p>
     */
    long REFRESH_FAILURE_MEMO_MILLIS = 1000L;

    /**
     * 刷新写完凭据后的固定等待，单位 ms。缓存钩子同步发布凭据，所以它不决定凭据
     * 何时可见，只决定 per-secret 刷新槽位何时释放（保留以维持既有行为）。
     */
    long REFRESH_SETTLE_MILLIS = 200L;

    String SECRETSMANAGER_PLUGIN_JAVA_OF_USER_AGENT = "aliyun-sdk-managed-credentials-providers-java-v2";

    int SECRETSMANAGER_PLUGIN_JAVA_OF_USER_AGENT_PRIORITY = 1;

    String PROJECT_VERSION = "2.0.0";

    String PROPERTIES_SECRET_NAMES_KEY = "secret_names";

    String PROPERTIES_MONITOR_PERIOD_MILLISECONDS_KEY = "monitor_period_milliseconds";

    String PROPERTIES_MONITOR_CUSTOMER_MILLISECONDS_KEY = "monitor_customer_milliseconds";

    String PROPERTIES_ROTATION_INTERVAL_KEY = "rotation_interval";

    String PROPERTIES_DELAY_INTERVAL_KEY = "delay_interval";

    String RAM_CREDENTIALS_SECRET_TYPE = "RamCredentials";

    String EXTENDED_CONFIG_PROPERTY_SECRET_SUB_TYPE = "SecretSubType";

    String RAM_USER_ACCESS_KEY_SECRET_SUB_TYPE = "RamUserAccessKey";

    String MONITOR_AK_STATUS_ACTION = "monitorAkStatus";

    String CUSTOM_MESSAGE_ACTION = "customMessage";

    String UPDATE_CREDENTIAL_ACTION = "updateCredential";

    String RECOVERY_GET_SECRET_ACTION = "recoveryGetSecret";

    String LOGGER_BASE_DIR_KEY = "base.dir";

    /** JVM 工作目录的系统属性名。 */
    String USER_DIR_PROPERTY = "user.dir";

    String DEFAULT_ROTATION_INTERVAL = "86400s";

    String DEFAULT_AUTOMATIC_ROTATION = "Enabled";

    String DEFAULT_CREDENTIAL_PROPERTIES_FILE_NAME = "managed_credentials_providers.properties";
}
