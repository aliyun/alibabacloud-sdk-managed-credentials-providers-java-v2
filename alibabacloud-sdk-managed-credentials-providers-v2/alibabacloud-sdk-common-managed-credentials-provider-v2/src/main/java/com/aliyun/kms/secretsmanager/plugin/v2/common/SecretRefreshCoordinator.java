package com.aliyun.kms.secretsmanager.plugin.v2.common;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/**
 * 单个 secret 的刷新状态：单飞、失败记忆以及等待在途刷新。
 *
 * <p>一个实例恰好拥有一个 secret。该 secret 的所有刷新决策都经由它，因此并发调用方
 * 无法在一次 KMS 调用进行中再启动第二次，重试路径也不会重复刚失败的刷新。</p>
 *
 * <p>调用<em>成功</em>的刷新被刻意不复用为“足够新”：失败的请求可能在 KMS 侧凭据变更
 * 之前就已签名，抑制刷新会导致用同样被拒绝的 AK 重试。只有正在进行的刷新和近期的失败
 * 会用于回答重试路径。</p>
 */
final class SecretRefreshCoordinator {

    enum RequestResult {
        /** 另一个调用方的刷新正在进行；其结果同样覆盖本调用方。 */
        IN_FLIGHT,
        /** 本调用方成为刷新者，必须执行（或调度）刷新。 */
        STARTED,
        /** 上一次刷新在记忆窗口内失败；再问 KMS 只会重复该失败。 */
        FAILED_RECENTLY,
        /** 该 secret 的令牌桶已无配额。 */
        THROTTLED
    }

    private final Lock lock = new ReentrantLock();
    private final Condition completed = this.lock.newCondition();
    private final long failureMemoNanos;

    private boolean inFlight;
    /** 单调时钟下的失败时间；0 表示自上次成功以来没有失败刷新。 */
    private long lastFailureNanos;

    SecretRefreshCoordinator(long failureMemoMillis) {
        this.failureMemoNanos = TimeUnit.MILLISECONDS.toNanos(failureMemoMillis);
    }

    /**
     * 阻塞式 {@code refreshSecretInfo} API 的请求：它必须真正刷新，因此刻意不查询失败记忆。
     * 在途刷新仍然优先于启动第二次刷新。
     */
    RequestResult requestRefresh(BooleanSupplier quotaAvailable) {
        return request(quotaAvailable, false);
    }

    /**
     * AK 过期重试路径的请求：刚失败的刷新在失败窗口内不会重复。成功的刷新不会抑制
     * 请求——失败请求所用的凭据可能比那次刷新更旧。
     */
    RequestResult requestRetry(BooleanSupplier quotaAvailable) {
        return request(quotaAvailable, true);
    }

    private RequestResult request(BooleanSupplier quotaAvailable, boolean reuseRecentResult) {
        this.lock.lock();
        try {
            if (this.inFlight) {
                return RequestResult.IN_FLIGHT;
            }
            if (reuseRecentResult && this.lastFailureNanos != 0L
                    && System.nanoTime() - this.lastFailureNanos <= this.failureMemoNanos) {
                return RequestResult.FAILED_RECENTLY;
            }
            if (!quotaAvailable.getAsBoolean()) {
                return RequestResult.THROTTLED;
            }
            this.inFlight = true;
            return RequestResult.STARTED;
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * 释放 {@link #STARTED} 占用的槽位，并为失败记忆记录失败。
     * 成功会清除失败记忆：上一次失败的原因已经过时。
     * 每次启动的刷新必须恰好调用一次，无论它以何种方式结束。
     */
    void complete(boolean success) {
        this.lock.lock();
        try {
            this.lastFailureNanos = success ? 0L : System.nanoTime();
            this.inFlight = false;
            this.completed.signalAll();
        } finally {
            this.lock.unlock();
        }
    }

    /**
     * 有界等待在途刷新，使未获得令牌的调用方能观察到新凭据，而不是在没有新凭据时返回。
     */
    void awaitCompletion(long timeoutMillis) {
        this.lock.lock();
        try {
            long remaining = TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            while (this.inFlight && remaining > 0) {
                remaining = this.completed.awaitNanos(remaining);
            }
        } catch (InterruptedException e) {
            // 中断只结束本次有界等待；保留中断标记，交由上层线程处理。
            Thread.currentThread().interrupt();
        } finally {
            this.lock.unlock();
        }
    }
}