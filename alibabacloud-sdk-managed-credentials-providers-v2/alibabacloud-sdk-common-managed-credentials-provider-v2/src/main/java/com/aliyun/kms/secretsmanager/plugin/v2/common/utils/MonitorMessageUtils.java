package com.aliyun.kms.secretsmanager.plugin.v2.common.utils;

import com.aliyun.kms.secretsmanager.plugin.v2.common.model.MonitorMessageInfo;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CacheClientConstant;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CommonLogger;

import java.util.concurrent.BlockingQueue;

public class MonitorMessageUtils {

    private MonitorMessageUtils() {
    }

    public static void addMessage(BlockingQueue<MonitorMessageInfo> blockingQueue, MonitorMessageInfo monitorMessageInfo) {
        if (!blockingQueue.offer(monitorMessageInfo)) {
            CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).errorf("execute {} fail with secret[{}] and error[{}]", monitorMessageInfo.getAction(), monitorMessageInfo.getSecretName(), monitorMessageInfo.getErrorMessage());
        }
    }
}