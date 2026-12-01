package com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.OssV2PluginAKExpireHandler;

import com.aliyun.kms.secretsmanager.plugin.v2.common.AKExpireHandler;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPlugin;
import com.aliyun.sdk.service.oss2.retry.Retryer;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CacheClientConstant;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CommonLogger;

import java.time.Duration;

/**
 * 在 AK 过期时请求异步 secret 刷新，并让 SDK 按自身节奏重试；非 AK 错误与重试预算
 * 委托给配置的重试器。
 *
 * <p>本类从不阻塞：刷新在插件的执行器上运行，重试延迟即为它留出发布新凭据的时间。
 * 请求是否可重试由插件按 secret 维度的协调器决定，该协调器会合并并发的失败，
 * 并在刷新被限流或刚刚失败时快速失败。</p>
 *
 * <p><b>内部实现，不属于对外 API</b>：仅为插件构建流程与同仓测试使用，随时可能调整。</p>
 */
public class OssV2PluginRetryer implements Retryer {

    /**
     * AK 过期失败后的首次重试延迟。在健康的 KMS 上，凭据会由刷新任务在该窗口内发布；
     * 后续尝试按线性退避，使较慢的 KMS 仍能被覆盖在重试预算之内。
     */
    private static final long AK_EXPIRE_RETRY_BASE_MILLIS = 300L;

    /** 单次延时的上限；避免自定义重试器的长预算把请求拖住。 */
    private static final long AK_EXPIRE_RETRY_MAX_MILLIS = 1_500L;

    private final Retryer delegate;
    private final AliyunSDKSecretsManagerPlugin secretsManagerPlugin;
    private final String realSecretName;
    private final AKExpireHandler<Exception> akExpireHandler;

    /** 客户端构建完成后设置；在此之前以及传输未知时为 {@code null}。 */
    private volatile Runnable idleConnectionEvictor;

    public OssV2PluginRetryer(Retryer delegate, AliyunSDKSecretsManagerPlugin secretsManagerPlugin,
                       String realSecretName, AKExpireHandler<Exception> akExpireHandler) {
        this.delegate = delegate;
        this.secretsManagerPlugin = secretsManagerPlugin;
        this.realSecretName = realSecretName;
        this.akExpireHandler = akExpireHandler != null
                ? akExpireHandler : new OssV2PluginAKExpireHandler();
    }

    @Override
    public boolean isErrorRetryable(Throwable error) {
        if (isAkExpire(error)) {
            boolean retryable = secretsManagerPlugin.refreshSecretInfoAsync(realSecretName);
            if (retryable) {
                evictIdleConnections();
            }
            return retryable;
        }
        return delegate.isErrorRetryable(error);
    }

    private boolean isAkExpire(Throwable error) {
        return error instanceof Exception && akExpireHandler.judgeAKExpire((Exception) error);
    }

    /**
     * 在客户端构建完成后注册，使凭据刷新可以丢弃池中的连接。尽力而为：驱逐失败绝不能
     * 替换 OSS 错误，也不能阻塞重试。
     */
    public void setIdleConnectionEvictor(Runnable idleConnectionEvictor) {
        this.idleConnectionEvictor = idleConnectionEvictor;
    }

    /**
     * 重试器运行时，SDK 已把失败的连接放回池中，因此重试可能租到 OSS 在 403 之后关闭的
     * 同一个 socket。此处关闭空闲连接，使重试新开一个连接。
     */
    private void evictIdleConnections() {
        Runnable evictor = idleConnectionEvictor;
        if (evictor == null) {
            return;
        }
        try {
            evictor.run();
        } catch (RuntimeException e) {
            CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).warnf(
                    "Failed to close idle OSS connections after an AK refresh; the retry reuses "
                            + "the pool and may hit a dead socket.", e);
        }
    }

    @Override
    public int maxAttempts() {
        return delegate.maxAttempts();
    }

    /**
     * 让异步刷新在下一次尝试前落地：300ms、600ms、900ms…… 上限 1.5 秒。刷新任务内部
     * 200ms 的落定时间不叠加到该延迟上——凭据在它开始之前就已经发布。
     */
    @Override
    public Duration retryDelay(int attemptCount, Throwable error) {
        if (isAkExpire(error)) {
            long delay = AK_EXPIRE_RETRY_BASE_MILLIS * Math.max(attemptCount, 1);
            return Duration.ofMillis(Math.min(delay, AK_EXPIRE_RETRY_MAX_MILLIS));
        }
        return delegate.retryDelay(attemptCount, error);
    }
}