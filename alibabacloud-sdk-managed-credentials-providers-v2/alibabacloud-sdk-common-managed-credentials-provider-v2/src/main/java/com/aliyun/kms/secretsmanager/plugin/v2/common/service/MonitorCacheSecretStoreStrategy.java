package com.aliyun.kms.secretsmanager.plugin.v2.common.service;

import com.aliyun.kms.secretsmanager.plugin.v2.common.model.MonitorMessageInfo;
import com.aliyuncs.kms.secretsmanager.client.v2.SecretCacheClient;
import com.aliyuncs.kms.secretsmanager.client.v2.cache.CacheSecretStoreStrategy;

import java.util.concurrent.BlockingQueue;

public interface MonitorCacheSecretStoreStrategy extends CacheSecretStoreStrategy {

    /**
     * 添加刷新钩子
     *
     * @param client 缓存客户端
     */
    void addRefreshHook(SecretCacheClient client);

    /**
     * 添加用于接收监控事件的阻塞队列
     *
     * @param blockingQueue 监控消息队列
     */
    void addMonitorQueue(BlockingQueue<MonitorMessageInfo> blockingQueue);
}
