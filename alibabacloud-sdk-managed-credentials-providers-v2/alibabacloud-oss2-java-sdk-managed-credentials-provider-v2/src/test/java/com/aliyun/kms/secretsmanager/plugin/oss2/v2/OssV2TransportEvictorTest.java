package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.OssV2TransportEvictor;
import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.OSSDualClient;
import com.aliyun.sdk.service.oss2.credentials.Credentials;
import com.aliyun.sdk.service.oss2.credentials.CredentialsProvider;
import com.aliyun.sdk.service.oss2.transport.HttpClient;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;

/**
 * {@link OssV2TransportEvictor} 的单元测试：三种真实 SDK 客户端的传输链路都能拿到
 * 空闲连接驱逐器，未知客户端/传输/管理器则安全降级为 {@code null}。
 */
public class OssV2TransportEvictorTest {

    private static final CredentialsProvider CREDENTIALS = new CredentialsProvider() {
        @Override
        public Credentials getCredentials() {
            return new Credentials("test-ak", "test-sk");
        }
    };

    @Test
    public void staticHelperCarriesNoState() {
        assertNotNull(new OssV2TransportEvictor());
    }

    @Test
    public void evictorClosesIdlePooledConnections() throws Exception {
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        PoolingHttpClientConnectionManager manager =
                PoolingHttpClientConnectionManagerBuilder.create().build();
        try (CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(manager)
                .disableAutomaticRetries()
                .build()) {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            executeGet(client, url);
            assertEquals("the first response must leave one idle connection",
                    1, manager.getTotalStats().getAvailable());

            OssV2TransportEvictor.poolingEvictor(manager).run();

            assertEquals("eviction must close the idle connection",
                    0, manager.getTotalStats().getAvailable());
        } finally {
            server.stop(0);
        }
    }

    private static void executeGet(CloseableHttpClient client, String url) throws IOException {
        try (CloseableHttpResponse response = client.execute(new HttpGet(url))) {
            EntityUtils.consume(response.getEntity());
            assertEquals(200, response.getCode());
        }
    }

    @Test
    public void syncClientYieldsEvictor() throws Exception {
        OSSClient client = OSSClient.newBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(CREDENTIALS)
                .build();
        try {
            Runnable evictor = OssV2TransportEvictor.resolve(client);
            assertNotNull(evictor);
            evictor.run();
            evictor.run();
        } finally {
            client.close();
        }
    }

    @Test
    public void asyncClientYieldsEvictor() throws Exception {
        OSSAsyncClient client = OSSAsyncClient.newBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(CREDENTIALS)
                .build();
        try {
            Runnable evictor = OssV2TransportEvictor.resolve(client);
            assertNotNull(evictor);
            evictor.run();
        } finally {
            client.close();
        }
    }

    @Test
    public void dualClientEvictsBothTransports() throws Exception {
        OSSDualClient client = OSSDualClient.newBuilder()
                .region("cn-hangzhou")
                .credentialsProvider(CREDENTIALS)
                .build();
        try {
            Runnable evictor = OssV2TransportEvictor.resolve(client);
            assertNotNull(evictor);
            evictor.run();
        } finally {
            client.close();
        }
    }

    @Test
    public void unknownClientYieldsNoEvictor() {
        assertNull(OssV2TransportEvictor.resolve(new AutoCloseable() {
            @Override
            public void close() {
            }
        }));
    }

    @Test
    public void unknownTransportYieldsNoEvictor() throws Exception {
        assertNull(OssV2TransportEvictor.fromTransport(mock(HttpClient.class)));
    }

    @Test
    public void nonPoolingManagerYieldsNoEvictor() {
        assertNull(OssV2TransportEvictor.poolingEvictor(new Object()));
    }
}