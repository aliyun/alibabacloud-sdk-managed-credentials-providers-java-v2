package com.aliyun.kms.secretsmanager.plugin.v2.common;


import com.aliyun.kms.secretsmanager.plugin.v2.common.auth.SecretsManagerPluginCredentials;
import com.aliyun.kms.secretsmanager.plugin.v2.common.model.MonitorMessageInfo;
import com.aliyun.kms.secretsmanager.plugin.v2.common.model.SecretsManagerPluginCredentialsProvider;
import com.aliyun.kms.secretsmanager.plugin.v2.common.service.*;
import com.aliyun.credentials.provider.AlibabaCloudCredentialsProvider;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.ConfigLoader;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.Constants;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.CredentialsUtils;
import com.aliyun.kms.secretsmanager.plugin.v2.common.utils.StringUtils;
import com.aliyuncs.kms.secretsmanager.client.v2.SecretCacheClient;
import com.aliyuncs.kms.secretsmanager.client.v2.SecretCacheClientBuilder;
import com.aliyuncs.kms.secretsmanager.client.v2.exception.CacheSecretException;
import com.aliyuncs.kms.secretsmanager.client.v2.model.RegionInfo;
import com.aliyuncs.kms.secretsmanager.client.v2.model.SecretInfo;
import com.aliyuncs.kms.secretsmanager.client.v2.service.DefaultSecretManagerClientBuilder;
import com.aliyuncs.kms.secretsmanager.client.v2.service.FullJitterBackoffStrategy;
import com.aliyuncs.kms.secretsmanager.client.v2.service.RefreshSecretStrategy;
import com.aliyuncs.kms.secretsmanager.client.v2.service.UserAgentManager;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CacheClientConstant;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CommonLogger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

public class AliyunSDKSecretsManagerPlugin {

    private SecretCacheClient secretCacheClient;
    private SecretsManagerPluginCacheHook secretsManagerPluginCacheHook;
    private MonitorCacheSecretStoreStrategy cacheSecretStoreStrategy;
    private ConcurrentHashMap<String, TokenBucket> refreshTimestampMap = new ConcurrentHashMap<>();
    private ConcurrentHashMap<String, SecretRefreshCoordinator> refreshCoordinators = new ConcurrentHashMap<>();

    private static final String REFRESH_THREAD_NAME = "secretsmanager-plugin-refresh";

    /**
     * 执行通过 {@link #refreshSecretInfoAsync} 请求的刷新。调用方是 SDK 重试器，它可能位于
     * 共享的 HTTP 回调线程上，因此 KMS 往返不能阻塞该线程。一条线程足够：协调器已按 secret
     * 合并请求，只有没有其他刷新正在进行时才会存在任务。
     */
    private final ExecutorService refreshExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, REFRESH_THREAD_NAME);
        thread.setDaemon(true);
        return thread;
    });
    private AlibabaCloudCredentialsProvider credentialsProvider;
    private List<RegionInfo> regionInfoList;
    private List<String> secretNames;
    private SecretExchange secretExchange;
    private SecretRecoveryStrategy secretRecoveryStrategy;
    private SecretsManagerPluginCredentialsProviderLoader secretsManagerPluginCredentialsProviderLoader;
    private RefreshSecretStrategy refreshSecretStrategy;
    private volatile boolean isShutdown;


    public AliyunSDKSecretsManagerPlugin() {
        this.secretsManagerPluginCredentialsProviderLoader = new DefaultSecretsManagerPluginCredentialsProviderLoader();
        AliyunSDKSecretsManagerPluginsManager.registerClientInstance(this);
    }

    /**
     * 供 Spring Bean 使用。
     */
    public AliyunSDKSecretsManagerPlugin(final SecretsManagerPluginCredentialsProviderLoader secretsManagerPluginCredentialsProviderLoader) {
        this.secretsManagerPluginCredentialsProviderLoader = secretsManagerPluginCredentialsProviderLoader;
        AliyunSDKSecretsManagerPluginsManager.registerClientInstance(this);
    }

    public void init() throws CacheSecretException {
        if (this.secretsManagerPluginCredentialsProviderLoader == null) {
            throw new IllegalArgumentException("the secret manager plugin credentials provider loader is null");
        }
        initLogger();
        UserAgentManager.registerUserAgent(Constants.SECRETSMANAGER_PLUGIN_JAVA_OF_USER_AGENT, Constants.SECRETSMANAGER_PLUGIN_JAVA_OF_USER_AGENT_PRIORITY, Constants.PROJECT_VERSION);
        SecretsManagerPluginCredentialsProvider secretsManagerPluginCredentialsProvider = this.secretsManagerPluginCredentialsProviderLoader.load();
        this.credentialsProvider = secretsManagerPluginCredentialsProvider.getCredentialsProvider();
        this.regionInfoList = secretsManagerPluginCredentialsProvider.getRegionInfoList();
        this.secretNames = secretsManagerPluginCredentialsProvider.getSecretNames();
        this.secretExchange = secretsManagerPluginCredentialsProvider.getSecretExchange();
        this.secretRecoveryStrategy = secretsManagerPluginCredentialsProvider.getSecretRecoveryStrategy();
        this.cacheSecretStoreStrategy = secretsManagerPluginCredentialsProvider.getRefreshableCacheSecretStoreStrategy();
        this.refreshSecretStrategy = secretsManagerPluginCredentialsProvider.getRefreshSecretStrategy();
        if (this.credentialsProvider == null && (this.regionInfoList == null || this.regionInfoList.isEmpty())) {
            throw new IllegalArgumentException("the alibaba cloud credentials provider or region info list is null");
        }
        initSecretManagerClient();
        new Thread(() -> {
            for (String secretName : this.secretNames) {
                try {
                    this.refreshSecretInfo(secretName);
                } catch (Exception e) {
                    CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).errorf("action:refreshSecret", e);
                }
            }
        }).start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                this.shutdown();
            } catch (IOException e) {
                CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).errorf("action:shutdown", e);
            }
        }));
        CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).infof("SecretsManagerPlugin init success");
    }

    private void initLogger() {
        String baseDir = System.getProperty(Constants.LOGGER_BASE_DIR_KEY);
        if (baseDir == null) {
            baseDir = System.getProperty(Constants.USER_DIR_PROPERTY);
            System.setProperty(Constants.LOGGER_BASE_DIR_KEY, baseDir);
        }
        CommonLogger.registerLogger(CacheClientConstant.MODE_NAME, LoggerFactory.getLogger(CacheClientConstant.MODE_NAME));
    }

    /**
     * 初始化Secret Manager Client
     *
     * @throws CacheSecretException
     */
    private void initSecretManagerClient() throws CacheSecretException {
        BlockingQueue<MonitorMessageInfo> blockingQueue = new LinkedBlockingQueue<>(Constants.MONITOR_QUEUE_CAPACITY);
        this.secretsManagerPluginCacheHook = new SecretsManagerPluginCacheHook(blockingQueue, this.secretRecoveryStrategy);
        DefaultSecretManagerClientBuilder clientBuilder = DefaultSecretManagerClientBuilder.standard();
        String configName = ConfigLoader.getConfigName();
        if (StringUtils.isEmpty(configName)) {
            configName = Constants.DEFAULT_CREDENTIAL_PROPERTIES_FILE_NAME;
        }
        clientBuilder.withCustomConfigFile(configName);
        if (this.credentialsProvider != null) {
            clientBuilder.withCredentialsProvider(this.credentialsProvider);
        }
        if (this.regionInfoList != null) {
            for (RegionInfo regionInfo : regionInfoList) {
                clientBuilder.addRegion(regionInfo);
            }
        }
        clientBuilder.withBackoffStrategy(new FullJitterBackoffStrategy(Constants.RETRY_MAX_ATTEMPTS, Constants.RETRY_INITIAL_INTERVAL_MILLS, Constants.CAPACITY));
        SecretCacheClientBuilder secretCacheClientBuilder = SecretCacheClientBuilder.newCacheClientBuilder(clientBuilder.build())
                .withRefreshSecretStrategy(this.refreshSecretStrategy)
                .withSecretCacheHook(this.secretsManagerPluginCacheHook).withLogger(LoggerFactory.getLogger(Constants.LOGGER_NAME));
        if (this.cacheSecretStoreStrategy == null) {
            this.cacheSecretStoreStrategy = new MonitorMemoryCacheSecretStoreStrategy();
        }
        this.cacheSecretStoreStrategy.addMonitorQueue(blockingQueue);
        secretCacheClientBuilder.withCacheSecretStrategy(this.cacheSecretStoreStrategy);
        this.secretCacheClient = secretCacheClientBuilder.build();
        this.cacheSecretStoreStrategy.addRefreshHook(this.secretCacheClient);
    }

    public SecretInfo getSecretInfo(String secretName) throws CacheSecretException {
        return secretCacheClient.getSecretInfo(secretName);
    }

    public SecretsManagerPluginCredentials getAccessKey(String secretName) throws CacheSecretException {
        SecretInfo secretInfo = getSecretInfo(secretName);
        return CredentialsUtils.generateCredentialsBySecret(secretInfo.getSecretValue());
    }

    public void registerSecretsManagerPluginUpdater(String secretName, SecretsManagerPluginCredentialUpdater secretsManagerPluginUpdater) {
        this.secretsManagerPluginCacheHook.registerSecretsManagerPluginUpdater(secretName, secretsManagerPluginUpdater);
    }

    public void closeSecretsManagerPluginUpdaterAndClient(String secretName, Object client) throws IOException {
        this.secretsManagerPluginCacheHook.closeSecretsManagerPluginUpdaterAndClient(secretName, client);
    }

    public void closeSecretsManagerPluginUpdaterAndClient(Set<Class<? extends SecretsManagerPluginCredentialUpdater>> updaterClasses) throws IOException {
        this.secretsManagerPluginCacheHook.closeSecretsManagerPluginUpdaterAndClient(updaterClasses);
    }

    public String getSecretName(String userSecretName) {
        return this.secretExchange.exchangeSecretName(userSecretName);
    }

    /**
     * 阻塞式刷新入口（初始化、Spring Bean、外部调用方）：secret 刷新完成后返回；
     * 若其他调用方正在刷新，则在有界等待之后返回。
     */
    public void refreshSecretInfo(String secretName) {
        SecretRefreshCoordinator coordinator = getRefreshCoordinator(secretName);
        SecretRefreshCoordinator.RequestResult result =
                coordinator.requestRefresh(() -> this.judgeRefreshSecretInfo(secretName));
        if (result == SecretRefreshCoordinator.RequestResult.STARTED) {
            runRefresh(secretName, coordinator, true);
        } else if (result == SecretRefreshCoordinator.RequestResult.IN_FLIGHT) {
            coordinator.awaitCompletion(Constants.REFRESH_IN_FLIGHT_WAIT_MILLIS);
        }
    }

    /**
     * SDK 重试路径使用的非阻塞刷新入口。
     *
     * <p>每个 secret 最多只有一次 KMS 调用，且运行在本插件的执行器上。并发的 AK 过期错误
     * 共享同一次刷新；刚刚失败的刷新会让调用方在 {@link Constants#REFRESH_FAILURE_MEMO_MILLIS}
     * 内快速失败，而不是重复同一个 KMS 错误。最近的<em>成功</em>不会被复用：失败的请求
     * 可能在 KMS 侧凭据变更之前就已签名，因此重新刷新可能正是所需。</p>
     *
     * @return 失败的请求是否值得重试：刷新正在进行，或本次调用启动了刷新。
     *         {@code false} 表示刷新被限流或刚刚失败——重试只会用同样被拒绝的凭据重新签名。
     */
    public boolean refreshSecretInfoAsync(String secretName) {
        SecretRefreshCoordinator coordinator = getRefreshCoordinator(secretName);
        SecretRefreshCoordinator.RequestResult result =
                coordinator.requestRetry(() -> this.judgeRefreshSecretInfo(secretName));
        if (result == SecretRefreshCoordinator.RequestResult.STARTED) {
            try {
                this.refreshExecutor.execute(() -> runRefresh(secretName, coordinator, false));
            } catch (RejectedExecutionException e) {
                // 执行器已随 shutdown() 关停：按刷新未启动返回 false，调用方不再重试。
                coordinator.complete(false);
                return false;
            }
            return true;
        }
        return result != SecretRefreshCoordinator.RequestResult.FAILED_RECENTLY
                && result != SecretRefreshCoordinator.RequestResult.THROTTLED;
    }

    private SecretRefreshCoordinator getRefreshCoordinator(String secretName) {
        return this.refreshCoordinators.computeIfAbsent(secretName,
                key -> new SecretRefreshCoordinator(Constants.REFRESH_FAILURE_MEMO_MILLIS));
    }

    /**
     * 执行一次刷新，无论结果如何都释放协调器槽位。
     *
     * @param propagate KMS 失败是否重新抛给调用方；同步入口保持原有约定，执行器任务只记录日志
     */
    private void runRefresh(String secretName, SecretRefreshCoordinator coordinator,
                            boolean propagate) {
        boolean success = false;
        try {
            success = this.secretCacheClient.refreshNow(secretName);
            if (!success) {
                CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME)
                        .errorf("action:Refresh, secret[{}] refreshNow returned false", secretName);
            } else {
                Thread.sleep(Constants.REFRESH_SETTLE_MILLIS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME)
                    .errorf("action:Refresh", e);
        } catch (RuntimeException e) {
            CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME)
                    .errorf("action:Refresh", e);
            if (propagate) {
                throw e;
            }
        } finally {
            coordinator.complete(success);
        }
    }

    private boolean judgeRefreshSecretInfo(String secretName) {
        TokenBucket newTokenBucket = new TokenBucket(Constants.DEFAULT_MAX_TOKEN_NUMBER, Constants.DEFAULT_RATE_LIMIT_PERIOD);
        TokenBucket tokenBucket = this.refreshTimestampMap.putIfAbsent(secretName, newTokenBucket);
        if (tokenBucket != null) {
            return tokenBucket.hasQuota();
        }
        return newTokenBucket.hasQuota();
    }

    public void shutdown() throws IOException {
        if (!this.isShutdown) {
            this.isShutdown = true;
            this.refreshExecutor.shutdownNow();
            // shutdownNow 丢弃的排队任务不会执行 runRefresh 的 finally，协调器槽位须在此释放，
            // 否则该 secret 的后续刷新请求始终观察到 IN_FLIGHT。
            for (SecretRefreshCoordinator coordinator : this.refreshCoordinators.values()) {
                coordinator.complete(false);
            }
            try {
                secretCacheClient.close();
            } catch (IllegalStateException e) {
                CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).errorf("action:shutdown", e);
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).errorf("action:shutdown", e);
            }
        }
    }

    public void setSecretsManagerPluginCredentialsProviderLoader(SecretsManagerPluginCredentialsProviderLoader secretsManagerPluginCredentialsProviderLoader) {
        this.secretsManagerPluginCredentialsProviderLoader = secretsManagerPluginCredentialsProviderLoader;
    }

    class TokenBucket {

        private Lock lock = new ReentrantLock();

        public TokenBucket(long maxTokens, long rate) {
            this.maxTokens = maxTokens;
            this.currentTokens = maxTokens;
            this.rate = rate;
            this.lastUpdateTime = System.currentTimeMillis();
        }

        /**
         * 当前的Token数量
         */
        private long currentTokens;

        /**
         * 最大容量
         */
        private long maxTokens;

        /**
         * 每隔多长时间,增加一个Token
         */
        private long rate;

        /**
         * 上次补充token时间
         */
        private long lastUpdateTime;

        boolean hasQuota() {
            this.lock.lock();
            try {
                long now = System.currentTimeMillis();
                long newTokens = (long) ((now - this.lastUpdateTime) * 1.0 / this.rate);
                if (newTokens > 0) {
                    this.lastUpdateTime = now;
                }
                this.currentTokens += newTokens;
                if (this.currentTokens > this.maxTokens) {
                    this.currentTokens = this.maxTokens;
                }
                long remaining = this.currentTokens - 1;
                if (remaining >= 0) {
                    this.currentTokens = remaining;
                    return true;
                }
            } finally {
                this.lock.unlock();
            }
            return false;
        }
    }
}
