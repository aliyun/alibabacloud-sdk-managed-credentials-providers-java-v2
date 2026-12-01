package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.v2.common.DefaultAKExpireHandler;
import com.aliyun.sdk.service.oss2.exceptions.OperationException;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CacheClientConstant;
import com.aliyuncs.kms.secretsmanager.client.v2.utils.CommonLogger;

import java.lang.reflect.UndeclaredThrowableException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** 在 OSS 服务错误中识别 AK 过期。 */
public class OssV2PluginAKExpireHandler extends DefaultAKExpireHandler<Exception> {

    private static final String INVALID_ACCESS_KEY_ID = "InvalidAccessKeyId";

    private static final int HTTP_STATUS_FORBIDDEN = 403;

    private static final String[] DEFAULT_AK_EXPIRE_CODES = new String[]{
            INVALID_ACCESS_KEY_ID
    };

    /**
     * 针对会剥掉失败 HEAD 请求错误体的端点或代理的防御性兜底：此时 SDK 无法解析错误码，
     * 只能报告 {@code 403} 与 {@code BadErrorResponse} / "Empty body"。这与 v1 的
     * "Unknown" + 空响应体情形一致。
     *
     * <p>标准 OSS 端点（2026-11-17 用 SDK 0.6.1 观测）即使对 HEAD 请求也会返回可解析的
     * 响应体，并报告 {@code InvalidAccessKeyId}，因此通常不会走到该分支；保留它是为了
     * 应对行为异常的网关。</p>
     */
    private static final String BAD_ERROR_RESPONSE_CODE = "BadErrorResponse";
    private static final String UNKNOWN_ERROR_CODE = "Unknown";
    private static final String EMPTY_BODY_MESSAGE = "Empty body";
    private static final String V1_EMPTY_BODY_MESSAGE = "No body in response, http status code 403";

    private static final AtomicBoolean EMPTY_BODY_FALLBACK_WARNING_LOGGED = new AtomicBoolean(false);

    private final Set<String> expireCodeSet;

    public OssV2PluginAKExpireHandler() {
        expireCodeSet = new HashSet<>();
        Collections.addAll(expireCodeSet, DEFAULT_AK_EXPIRE_CODES);
    }

    public OssV2PluginAKExpireHandler(String[] additionalCodes) {
        expireCodeSet = new HashSet<>();
        Collections.addAll(expireCodeSet, DEFAULT_AK_EXPIRE_CODES);
        if (additionalCodes != null) {
            Collections.addAll(expireCodeSet, additionalCodes);
        }
    }

    @Override
    public String getErrorCode(Exception e) {
        ServiceException se = findServiceException(e);
        return se != null ? se.errorCode() : "";
    }

    @Override
    public String getAKExpireCode() {
        return DEFAULT_AK_EXPIRE_CODES[0];
    }

    @Override
    public boolean judgeAKExpire(Exception e) {
        ServiceException se = findServiceException(e);
        if (se == null) {
            return false;
        }
        String code = se.errorCode();
        if (expireCodeSet.contains(code)) {
            return true;
        }
        if (isEmptyBodyForbidden(se)) {
            warnEmptyBodyFallbackOnce();
            return true;
        }
        return false;
    }

    /**
     * 空响应体分支是一种启发式判断：剥掉 OSS 错误体的网关会让真实的权限 403 看起来
     * 与 AK 过期一模一样。此处只告警一次，便于把一次计划外的凭据刷新追溯到该兜底。
     */
    private static void warnEmptyBodyFallbackOnce() {
        if (EMPTY_BODY_FALLBACK_WARNING_LOGGED.compareAndSet(false, true)) {
            CommonLogger.getCommonLogger(CacheClientConstant.MODE_NAME).warnf(
                    "A 403 without a parseable OSS error body treated as an expired AccessKey; "
                            + "a gateway that strips error bodies makes genuine permission errors "
                            + "trigger one extra refresh.");
        }
    }

    /**
     * OSS 对 HEAD 请求报告 AK 过期的方式，就是返回一个不含可解析响应体的 403。
     * 同样形状的真实权限错误最多只多触发一次凭据刷新；重试器仍然只在刷新后的凭据
     * 发生变化时才重试。
     */
    private static boolean isEmptyBodyForbidden(ServiceException e) {
        if (e.statusCode() != HTTP_STATUS_FORBIDDEN) {
            return false;
        }
        String code = e.errorCode();
        if (!BAD_ERROR_RESPONSE_CODE.equalsIgnoreCase(code)
                && !UNKNOWN_ERROR_CODE.equalsIgnoreCase(code)) {
            return false;
        }
        String message = e.errorMessage();
        return message.startsWith(EMPTY_BODY_MESSAGE) || V1_EMPTY_BODY_MESSAGE.equals(message);
    }

    /**
     * 逐层解开代理/操作包装，找到 {@link ServiceException}。
     *
     * <p>刻意采用迭代：自定义 {@code Throwable} 可以构成 cause 环（Java 只拒绝自引用，
     * 不拒绝更长的环），递归会因此以 {@code StackOverflowError} 结束。身份集合既能阻断
     * 环，又不会截断一条长的合法链。</p>
     */
    static ServiceException findServiceException(Throwable t) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        while (t != null && seen.add(t)) {
            if (t instanceof ServiceException) {
                return (ServiceException) t;
            }

            if (t instanceof OperationException) {
                Throwable contained = t.getCause();
                while (contained != null && seen.add(contained)) {
                    if (contained instanceof ServiceException) {
                        return (ServiceException) contained;
                    }
                    contained = contained.getCause();
                }
            }

            if (t instanceof UndeclaredThrowableException) {
                t = ((UndeclaredThrowableException) t).getUndeclaredThrowable();
            } else {
                t = t.getCause();
            }
        }
        return null;
    }
}