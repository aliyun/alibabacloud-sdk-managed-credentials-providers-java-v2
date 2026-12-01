# Alibaba OSS Java SDK (V2.0) Managed Credentials Provider

Provides managed credentials support for [Alibaba Cloud OSS Java SDK V2](https://github.com/aliyun/alibabacloud-oss-java-sdk-v2) (`alibabacloud-oss-v2`). Applications can use OSS SDK V2 with managed RAM credentials stored in Secrets Manager, with automatic credential refresh and AK expiration retry.

Read this in other languages: [English](README.md), [简体中文](README.zh-cn.md)

## Requirements

* Java 1.8 or later (synchronous); Java 9+ for async clients (SDK transport limitation)
* Your secret must be a managed RAM credential in Secrets Manager

## Background

When applications use Alibaba Cloud SDK to call Alibaba Cloud Open APIs, access keys are traditionally used to authenticate to the cloud service. While access keys are easy to use, they present security risks that could be leveraged by adversarial developers or external threats.

Alibaba Cloud Secrets Manager is a solution that helps mitigate the risks by allowing organizations to centrally manage access keys for all applications, allowing automatic or manual rotation without interrupting the applications. The managed access keys in Secrets Manager are called [Managed RAM Credentials](https://www.alibabacloud.com/help/en/kms/key-management-service/user-guide/manage-and-use-ram-secrets).

For more advantages of using Secrets Manager, refer to [Secrets Manager Overview](https://www.alibabacloud.com/help/en/kms/key-management-service/user-guide/secret-management-overview).

## Client Mechanism

Applications use the access key that is managed by Secrets Manager via the **Secret Name** representing the access key.

The Managed Credentials Provider periodically obtains the Access Key represented by the secret name and supplies it to OSS SDK V2 when accessing OSS services. The provider normally refreshes the locally cached access key at a specified interval, which is configurable.

However, there are circumstances where the cached access key is no longer valid, which typically happens when emergent access key rotation is performed by administrators in Secrets Manager to respond to a leakage incident. Using an invalid access key to call Open APIs usually results in a `403` with error code `InvalidAccessKeyId`. The plugin refreshes the cached access key immediately and allows the SDK to retry the failed operation when the refreshed credentials actually changed.

Application developers can override or extend the error codes that trigger AK expiration handling. See [Custom AK Expire Handler](#custom-ak-expire-handler).

## Installation

```xml
<dependency>
    <groupId>com.aliyun.oss</groupId>
    <artifactId>alibabacloud-oss-v2</artifactId>
    <version>[0.3.0,0.6.1]</version>
</dependency>
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>alibabacloud-sdk-oss2-managed-credentials-provider-v2</artifactId>
    <version>2.0.0</version>
</dependency>
```

> The `alibabacloud-oss-v2` dependency is declared `provided`; you must add it explicitly. The plugin is compatible with versions 0.3.0 through 0.6.1.

## Configuration

Use `managed_credentials_providers.properties` on the classpath to configure access to KMS. See the [configuration guide](../../README_config.md) for all supported credential types and options.

```properties
credentials_type=ecs_ram_role
credentials_role_name=<roleName>
cache_client_region_id=[{"regionId":"<regionId>"}]
```

## Usage

### Step 1: Sync client

```java
import com.aliyun.kms.secretsmanager.plugin.oss2.v2.ProxyOSSV2Client;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.paginator.ListBucketsIterable;

public class Example {
    public static void main(String[] args) throws Exception {
        try (OSSClient client = ProxyOSSV2Client.newBuilder()
                .region("<regionId>")
                .secretName("<secretName>")
                .build()) {
            ListBucketsIterable paginator = client.listBucketsPaginator(
                ListBucketsRequest.newBuilder().build());
            for (ListBucketsResult result : paginator) {
                for (BucketSummary info : result.buckets()) {
                    System.out.printf("bucket: name:%s, region:%s, storageClass:%s\n",
                        info.name(), info.region(), info.storageClass());
                }
            }
        }
    }
}
```

`ProxyOSSV2Client.newBuilder()` returns a builder implementing `BaseClientBuilder` — every native OSS v2 builder option (region, endpoint, timeouts, retry, user-agent, etc.) is a first-class fluent method. Set `secretName(...)` and finish with the no-arg `build()`:

```java
OSSClient ossClient = ProxyOSSV2Client.newBuilder()
    .region("<regionId>")
    .secretName("<secretName>")
    .retryMaxAttempts(5)
    .connectTimeout(Duration.ofSeconds(10))
    .build();
```

All native options are forwarded to the SDK's own builder unchanged. `credentialsProvider(...)` throws `UnsupportedOperationException` — the plugin injects its managed provider at `build()`. `close()` closes that client's transport and deregisters its credential updater; `OSSClient` implements `AutoCloseable`, so try-with-resources is appropriate for short-lived clients. Process-wide plugin resources are released separately — see [Step 2](#step-2-long-lived-client).

### Step 2: Long-lived client

Creating an `OSSClient` allocates transport resources and registers a credential updater with the Secrets Manager plugin. Use a lazily initialized singleton: create the client on the first `getClient()` call, reuse it for all subsequent requests, and release resources only when the application stops. Do not create and close a client per request — `close()` deregisters the credential updater, and rebuilding per request prevents credential caching and refresh from taking effect across requests.

The lifecycle methods have different scopes:

| Method | Scope | What it releases |
|---|---|---|
| `OSSClient.close()` | One client | Closes that client's transport and deregisters its credential updater. Other clients are unaffected. |
| `SecretsManagerOssV2PluginManager.destroy()` | All clients created by the OSS plugin | Closes every OSS client owned by the plugin and stops the plugin's refresh executor. Does not release the process-wide Secrets Manager cache, and does not end the process. |
| `AliyunSDKSecretsManagerPluginsManager.shutdown()` | Process-wide plugin resources | Closes the shared Secrets Manager cache and its refresh/monitor threads. Call once before the application exits; the plugin cannot be reused in the same process afterwards. |

> **`shutdown()` is application-scoped, not request-scoped.** The try/finally below wraps the entire `main` lifetime, not one business call. Never call `shutdown()` after an individual OSS call or per request — it destroys the process-wide singleton that all requests share.

```java
import com.aliyun.kms.secretsmanager.plugin.oss2.v2.ProxyOSSV2Client;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPluginsManager;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.*;
import com.aliyun.sdk.service.oss2.paginator.ListBucketsIterable;

public class Application {
    private static volatile OSSClient client;

    // Lazily initialized singleton: double-checked locking keeps creation thread-safe
    // and lets shutdown() observe whether the client was ever created.
    public static OSSClient getClient() {
        OSSClient current = client;
        if (current == null) {
            synchronized (Application.class) {
                current = client;
                if (current == null) {
                    current = ProxyOSSV2Client.newBuilder()
                            .region("<regionId>")
                            .secretName("<secretName>")
                            .build();
                    client = current;
                }
            }
        }
        return current;
    }

    /** Call once when the application stops. */
    public static void shutdown() {
        OSSClient current = client;
        if (current != null) {
            try {
                current.close();
            } catch (Exception e) {
                // A failure while closing a client must not block application shutdown.
            }
        }
        try {
            AliyunSDKSecretsManagerPluginsManager.shutdown();
        } catch (Exception e) {
            // The plugin was never initialized; there is nothing to release.
        }
    }

    public static void main(String[] args) {
        // The try block spans the application's whole lifetime, from startup to exit.
        // Requests call getClient() themselves; shutdown() is never part of a request.
        try {
            runApplication();
        } finally {
            // The process is exiting: release process-wide resources once.
            shutdown();
        }
    }

    private static void runApplication() {
        // A real application starts its web container or message loop here and keeps
        // running; this single call only illustrates a business request.
        OSSClient client = getClient();
        ListBucketsIterable paginator = client.listBucketsPaginator(
                ListBucketsRequest.newBuilder().build());
        for (ListBucketsResult result : paginator) {
            for (BucketSummary info : result.buckets()) {
                System.out.println(info.name());
            }
        }
    }
}
```

When a container or framework manages the lifecycle, call `shutdown()` from its destroy callback (for example `@PreDestroy` in Spring), not at the end of each request. In a plain `main`, call it explicitly before returning; a JVM shutdown hook alone does not cover a normal return while plugin worker threads are still alive.

> `shutdown()` releases process-wide resources shared by every managed-credentials client in the JVM. Do not call it while the application still needs to create or use clients.

### Step 3: Async client

```java
import com.aliyun.kms.secretsmanager.plugin.oss2.v2.ProxyOSSV2AsyncClient;
import com.aliyun.sdk.service.oss2.OSSAsyncClient;
import com.aliyun.sdk.service.oss2.models.*;

public class Example {
    public static void main(String[] args) throws Exception {
        try (OSSAsyncClient client = ProxyOSSV2AsyncClient.newBuilder()
                .region("<regionId>")
                .secretName("<secretName>")
                .build()) {
            client.listBucketsAsync(ListBucketsRequest.newBuilder().build())
                .thenAccept(result -> {
                    for (BucketSummary info : result.buckets()) {
                        System.out.printf("bucket: name:%s, region:%s, storageClass:%s\n",
                            info.name(), info.region(), info.storageClass());
                    }
                })
                .join();
        }
    }
}
```

> **JDK requirement:** async clients require Java 9+ (SDK transport limitation).

### Dual client

`ProxyOSSV2DualClient.newBuilder()` provides sync and async APIs on one object. The builder surface is the same as the sync and async builders.

For the full OSS SDK V2 API, see the [OSS Java SDK V2 developer reference](https://www.alibabacloud.com/help/en/oss/developer-reference/oss-sdk-for-java-2-0).

## AK Expiration Retry and Stream Bodies

When a request fails with an expired AK, the plugin refreshes the credential and lets the SDK retry. The retry consumes the SDK's attempt budget (default `maxAttempts=3`, shared with network errors and throttling).

| Request body | Retry behaviour |
|---|---|
| `BinaryData.fromBytes` / `fromString` / `fromByteBuffer` | Replayable natively |
| `FileInputStream` (including `putObjectFromFile`) | Automatically wrapped for replay |
| `SeekableByteChannel` via `BinaryData.fromByteChannel` | Replayable natively |
| Other non-replayable streams | Not retried; credential is still refreshed for subsequent calls |

The limitation only matters on **manual credential rotation**. In normal operation the plugin refreshes ahead of expiry and requests never enter the retry path.

### Streams that are not retried

The following stream types are not replayable by the SDK. Requests with these bodies will not be retried on AK expiry, though the credential is still refreshed for subsequent calls.

| Source | Why non-replayable | Preferred alternative |
|---|---|---|
| Servlet / Spring `MultipartFile.getInputStream()`, `HttpServletRequest.getInputStream()` | Socket-backed; consumed on first attempt | `transferTo(tempFile)` then `putObjectFromFile` |
| HTTP response stream, `Socket.getInputStream()` | Peer cannot rewind | Write to temp file first, or `fromBytes` for small payloads |
| `Process.getInputStream()`, `PipedInputStream` | Producer cannot rewind | Redirect to temp file |
| JDBC `Blob.getBinaryStream()` / `Clob.getCharacterStream()` | Driver-held stream, no mark/reset | Write to temp file first |
| `GZIPInputStream` / `ZipInputStream` / `CipherInputStream` | Decoder state cannot be rewound | Compress/encrypt to temp file first |
| `Files.newInputStream(path)` | Returns `ChannelInputStream` — no mark support, no public channel accessor | `Files.newByteChannel` + `fromByteChannel`, `new FileInputStream`, or `putObjectFromFile` |
| Custom `FilterInputStream` wrapping `FileInputStream` | Plugin only recognises `FileInputStream` itself | Pass the raw `FileInputStream` |
| `BinaryData.fromByteChannel` with non-`SeekableByteChannel` | Cannot seek back to start | Use `SeekableByteChannel` or file-based approach |
| `BufferedInputStream` without explicit length | `markSupported()` is true, but SDK calls `mark(0)` and `reset()` fails when buffer is full | Pass the length, or use a replayable source |

For asynchronous clients (`ProxyOSSV2AsyncClient`), the same rule applies, but the failure
surfaces as an exceptionally completed `CompletableFuture` rather than a thrown exception.
A synchronous `catch (Exception e)` around the call does not observe it; attach a handler
with `whenComplete` / `exceptionally` if the caller needs to react to AK expiration.

## Custom AK Expire Handler

By default only `InvalidAccessKeyId` is treated as an expired credential. If an intermediary rewrites the error code, pass a handler with additional codes:

```java
OSSClient ossClient = ProxyOSSV2Client.newBuilder()
    .region("<regionId>")
    .secretName("<secretName>")
    .akExpireHandler(new OssV2PluginAKExpireHandler(new String[]{"CustomExpiredCode"}))
    .build();
```

Implement `AKExpireHandler<Exception>` for full control over which exceptions trigger a credential refresh.