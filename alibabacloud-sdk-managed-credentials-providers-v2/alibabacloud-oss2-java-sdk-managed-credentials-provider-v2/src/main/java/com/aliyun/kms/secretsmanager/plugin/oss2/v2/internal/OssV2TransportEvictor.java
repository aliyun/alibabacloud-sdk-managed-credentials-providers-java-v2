package com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal;

import com.aliyun.sdk.service.oss2.ClientOptions;
import com.aliyun.sdk.service.oss2.transport.HttpClient;
import com.aliyun.sdk.service.oss2.transport.apache5client.Apache5AsyncHttpClient;
import com.aliyun.sdk.service.oss2.transport.apache5client.Apache5HttpClient;
import com.aliyun.sdk.service.oss2.transport.apache5client.Apache5MixedHttpClient;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.nio.PoolingAsyncClientConnectionManager;
import org.apache.hc.core5.util.TimeValue;

import java.lang.reflect.Field;

/**
 * 对 OSS SDK 为客户端构建的连接池的尽力而为句柄。
 *
 * <p>当 OSS 返回 {@code InvalidAccessKeyId} 时，SDK 会在重试器运行之前把连接归还到池中，
 * 而重试通常落在 HC5 的 2 秒陈旧检查窗口之内。因此重试可能租到服务端刚刚关闭的那个 socket，
 * 以 {@code NoHttpResponseException} 失败。刷新时驱逐空闲连接可迫使重试改用新连接，同时
 * 不改动调用方配置的任何传输参数（超时、TLS、代理、DNS、池大小）：连接管理器是经由 SDK
 * 自身的对象取得的，而不是替换它。</p>
 *
 * <p>SDK 没有为这些内部结构提供公开访问器，因此这里通过反射沿
 * {@code clientImpl -> options -> httpClient()} 查找。若未来 SDK 改变该结构，客户端仍能在
 * 不驱逐连接的情况下工作，由重试预算兜住这一竞态。</p>
 *
 * <p><b>内部实现，不属于对外 API</b>：仅为插件构建流程与同仓测试使用，随时可能调整。</p>
 */
public final class OssV2TransportEvictor {

    private static final String FIELD_CLIENT_IMPL = "clientImpl";
    private static final String FIELD_OPTIONS = "options";
    private static final String FIELD_SYNC_CLIENT = "syncClient";
    private static final String FIELD_ASYNC_CLIENT = "asyncClient";

    private static final TimeValue ALL_IDLE = TimeValue.ZERO_MILLISECONDS;

    /**
     * 返回客户端池化传输的驱逐器；传输类型未知或无法触达 SDK 内部结构时返回 {@code null}。
     */
    public static Runnable resolve(AutoCloseable client) {
        try {
            Object impl = declaredField(client.getClass(), FIELD_CLIENT_IMPL).get(client);
            ClientOptions options =
                    (ClientOptions) declaredField(impl.getClass(), FIELD_OPTIONS).get(impl);
            return fromTransport(options.httpClient());
        } catch (ReflectiveOperationException | RuntimeException e) {
            // SDK 内部结构不可达时视为无驱逐器；调用方对 null 记一次性告警。
            return null;
        }
    }

    public static Runnable fromTransport(HttpClient transport) throws ReflectiveOperationException {
        if (transport instanceof Apache5HttpClient) {
            return poolingEvictor(((Apache5HttpClient) transport).getConnectionManager());
        }
        if (transport instanceof Apache5AsyncHttpClient) {
            return poolingEvictor(((Apache5AsyncHttpClient) transport).getConnectionManager());
        }
        if (transport instanceof Apache5MixedHttpClient) {
            Apache5MixedHttpClient mixed = (Apache5MixedHttpClient) transport;
            Runnable sync = fromTransport((HttpClient)
                    declaredField(Apache5MixedHttpClient.class, FIELD_SYNC_CLIENT).get(mixed));
            Runnable async = fromTransport((HttpClient)
                    declaredField(Apache5MixedHttpClient.class, FIELD_ASYNC_CLIENT).get(mixed));
            return () -> {
                sync.run();
                async.run();
            };
        }
        return null;
    }

    public static Runnable poolingEvictor(Object manager) {
        if (manager instanceof PoolingHttpClientConnectionManager) {
            PoolingHttpClientConnectionManager pool =
                    (PoolingHttpClientConnectionManager) manager;
            return () -> pool.closeIdle(ALL_IDLE);
        }
        if (manager instanceof PoolingAsyncClientConnectionManager) {
            PoolingAsyncClientConnectionManager pool =
                    (PoolingAsyncClientConnectionManager) manager;
            return () -> pool.closeIdle(ALL_IDLE);
        }
        return null;
    }

    private static Field declaredField(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}