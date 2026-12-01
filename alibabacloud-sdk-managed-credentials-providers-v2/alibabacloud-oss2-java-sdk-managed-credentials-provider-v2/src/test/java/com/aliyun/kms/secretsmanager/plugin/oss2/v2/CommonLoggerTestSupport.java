package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyuncs.kms.secretsmanager.client.v2.utils.CacheClientConstant;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CommonLogger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 为测试注册 Secrets Manager 客户端日志器。
 *
 * <p>插件通过 {@link CommonLogger} 记录日志，在该模式注册之前调用会抛异常。生产环境中
 * {@code AliyunSDKSecretsManagerPlugin.init()} 会完成注册，代码只会在 init 成功之后才
 * 触达插件；单元测试用 mock 的插件实例驱动，因此需要显式注册日志器。</p>
 */
final class CommonLoggerTestSupport {

    private CommonLoggerTestSupport() {
    }

    /** 用真实的 slf4j 日志器注册 {@code SecretsManagerClientV2} 模式。幂等。 */
    static void register() {
        register(LoggerFactory.getLogger(CacheClientConstant.MODE_NAME));
    }

    static void register(Logger logger) {
        CommonLogger.registerLogger(CacheClientConstant.MODE_NAME, logger);
    }
}