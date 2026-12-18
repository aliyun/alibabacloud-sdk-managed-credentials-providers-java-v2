# 阿里云 OSS Java SDK（V2.0）托管凭据插件

为 [阿里云 OSS Java SDK V2](https://github.com/aliyun/alibabacloud-oss-java-sdk-v2)（`alibabacloud-oss-v2`）提供托管凭据支持。应用程序可以使用托管在 Secrets Manager 中的 RAM 凭据访问 OSS SDK V2，支持自动凭据刷新和 AK 过期重试。

*其他语言版本: [English](README.md), [简体中文](README.zh-cn.md)*

## 要求

* 同步客户端需 Java 8+，异步客户端需 Java 9+，Spring Boot 3 示例需 Java 17+
* 凭据必须是 Secrets Manager 中的托管 RAM 凭据

## 背景

应用程序使用阿里云 SDK 调用阿里云 Open API 时，通常使用访问密钥（AccessKey）对云服务进行身份认证。虽然使用方便，但访问密钥存在安全风险，可能被恶意开发者或外部威胁利用。

阿里云 Secrets Manager（凭据管家）通过允许组织集中管理所有应用的访问密钥、支持自动或手动轮转而无需中断应用，帮助降低上述风险。Secrets Manager 中的托管访问密钥称为[托管 RAM 凭据](https://help.aliyun.com/zh/kms/key-management-service/user-guide/manage-and-use-ram-secrets)。

关于 Secrets Manager 的更多优势，请参考[凭据管家概述](https://help.aliyun.com/zh/kms/key-management-service/user-guide/secret-management-overview)。

## 客户端机制

应用程序通过代表访问密钥的**凭据名称（Secret Name）**使用 Secrets Manager 托管的访问密钥。

托管凭据插件定期获取凭据名称所代表的访问密钥，并在访问 OSS 服务时提供给 OSS SDK V2。插件按可配置的指定间隔刷新本地缓存的访问密钥。

但在某些情况下，缓存的访问密钥不再有效——通常发生在管理员在 Secrets Manager 中执行紧急访问密钥轮转以响应泄露事件时。使用无效访问密钥调用 Open API 通常会产生 `403` 错误，错误码为 `InvalidAccessKeyId`。插件会立即刷新缓存的访问密钥，当刷新后的凭据确实发生变化时，允许 SDK 重试失败的操作。

开发者可以覆盖或扩展触发 AK 过期处理的错误码。参见[自定义 AK 过期处理](#custom-ak-expire-handler)。

## 安装

```xml
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>alibabacloud-oss-v2</artifactId>
    <version>[0.3.0,0.6.1]</version>
</dependency>
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>alibabacloud-sdk-oss2-managed-credentials-provider-v2</artifactId>
    <version>2.0.0</version>
</dependency>
```

> `alibabacloud-oss-v2` 依赖声明为 `provided` 作用域，你必须显式添加。插件兼容 0.3.0 至 0.6.1 版本。

## 配置

使用 classpath 下的 `managed_credentials_providers.properties` 配置访问 KMS 的方式。全部凭据类型和配置项见[配置指南](../../README_config.zh-cn.md)。

```properties
credentials_type=ecs_ram_role
credentials_role_name=<roleName>
cache_client_region_id=[{"regionId":"<regionId>"}]
```

## 用法

### Spring Boot 接入（推荐）

在 Spring Boot 3 中，用 `ProxyOSSV2Client.newBuilder()` 指定 Bucket 所在地域 ID 和 KMS 托管凭据名称，无需填写 AccessKey。业务代码仍使用原生 `OSSClient`。

```java
import com.aliyun.kms.secretsmanager.plugin.oss2.v2.ProxyOSSV2Client;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPluginsManager;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Service;

import java.io.IOException;

@Configuration
public class OssConfig {
    @Bean(destroyMethod = "close")
    public OSSClient ossClient() {
        return ProxyOSSV2Client.newBuilder()
                .region("<ossRegionId>")
                .secretName("<secretName>")
                .build();
    }

    @PreDestroy
    public void shutdown() throws IOException {
        AliyunSDKSecretsManagerPluginsManager.shutdown();
    }
}

@Service
class OssService {
    @Autowired
    private OSSClient ossClient;

    public void upload(String bucket, String key) {
        ossClient.putObject(PutObjectRequest.newBuilder()
                .bucket(bucket)
                .key(key)
                .body(BinaryData.fromString("Hello OSS"))
                .build());
    }
}
```

### 同步客户端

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

`ProxyOSSV2Client.newBuilder()` 返回实现了 `BaseClientBuilder` 的 builder——所有原生 OSS v2 构建参数（region、endpoint、超时、重试、user-agent 等）都是它的链式方法。设置 `secretName(...)` 后用无参 `build()` 收口：

```java
OSSClient ossClient = ProxyOSSV2Client.newBuilder()
    .region("<regionId>")
    .secretName("<secretName>")
    .retryMaxAttempts(5)
    .connectTimeout(Duration.ofSeconds(10))
    .build();
```

所有原生参数原样转发给 SDK 自身的 builder。`credentialsProvider(...)` 会抛出 `UnsupportedOperationException`——插件在 `build()` 时注入托管凭据 provider。

以上示例使用 `try-with-resources` 关闭短期使用的客户端。常驻应用建议[长期持有客户端](#长期持有客户端)，关闭方式见[资源释放](#资源释放)。

### 异步客户端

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

> **JDK 要求：** 异步客户端需 Java 9+（SDK 传输层限制）。

### 双栈客户端

`ProxyOSSV2DualClient.newBuilder()` 在同一对象上同时提供同步和异步 API。Builder 用法与同步/异步 Builder 一致。

完整 OSS SDK V2 API 参见 [OSS Java SDK V2 开发者参考](https://help.aliyun.com/zh/oss/developer-reference/oss-sdk-for-java-2-0)。

## AK 过期重试与流式请求体

请求因 AK 过期失败时，插件刷新凭据并允许 SDK 重试。重试消耗 SDK 的尝试预算（默认 `maxAttempts=3`，与网络错误、限流共享）。

| 请求体类型 | 重试行为 |
|---|---|
| `BinaryData.fromBytes` / `fromString` / `fromByteBuffer` | SDK 原生支持重放 |
| `FileInputStream`（含 `putObjectFromFile`） | 自动包装为可重放流 |
| 基于 `SeekableByteChannel` 的 `BinaryData.fromByteChannel` | SDK 原生支持重放 |
| 其它不可重放流 | 不重试；凭据仍会刷新供后续调用使用 |

此限制仅在**手动轮转**时可能触发。正常运行中插件提前刷新凭据，请求不会进入重试路径。

### 不可重试的流

以下流类型 SDK 无法重放。使用这些请求体的请求在 AK 过期时不会重试，但凭据仍会刷新供后续调用。

| 来源 | 为何不可重放 | 推荐替代 |
|---|---|---|
| Servlet / Spring `MultipartFile.getInputStream()`、`HttpServletRequest.getInputStream()` | socket 支撑的一次性流，首次尝试已消费 | 先 `transferTo(tempFile)` 再 `putObjectFromFile` |
| HTTP 响应流、`Socket.getInputStream()` | 对端不会回退 | 落地临时文件后上传，或先 `fromBytes`（小数据） |
| `Process.getInputStream()`、`PipedInputStream` | 生产端无法回退 | 重定向到临时文件后上传 |
| JDBC `Blob.getBinaryStream()` / `Clob.getCharacterStream()` | 驱动持有的流，无 mark/reset | 先写入临时文件 |
| `GZIPInputStream` / `ZipInputStream` / `CipherInputStream` | 解码器状态不可回退 | 先压缩/加密到临时文件 |
| `Files.newInputStream(path)` | 返回 `ChannelInputStream`，不可 mark，且无公开 channel 访问器 | `Files.newByteChannel` + `fromByteChannel`，或 `new FileInputStream`、`putObjectFromFile` |
| 自定义 `FilterInputStream` 包装的 `FileInputStream` | 插件只识别 `FileInputStream` 本身 | 直接传原始 `FileInputStream` |
| 非 `SeekableByteChannel` 的 `BinaryData.fromByteChannel` | 无法 seek 回初始位置 | 改用 `SeekableByteChannel` 或文件 |
| 未显式指定长度的 `BufferedInputStream` | `markSupported()` 为 true，但 SDK 以 `mark(0)` 标记，缓冲读满后 `reset()` 抛错 | 传长度，或改用可重放方案 |

异步客户端（`ProxyOSSV2AsyncClient`）遵循同一规则，但失败以 `CompletableFuture` 异常完成
的形式出现，不会作为异常抛出。调用外的同步 `catch (Exception e)` 捕获不到；调用方若需
对 AK 过期作出反应，应通过 `whenComplete` / `exceptionally` 挂接处理。

<a id="custom-ak-expire-handler"></a>

## 自定义 AK 过期处理

默认只把 `InvalidAccessKeyId` 当作凭据过期。如果中间网关改写了错误码，可传入追加自定义码的 handler：

```java
OSSClient ossClient = ProxyOSSV2Client.newBuilder()
    .region("<regionId>")
    .secretName("<secretName>")
    .akExpireHandler(new OssV2PluginAKExpireHandler(new String[]{"CustomExpiredCode"}))
    .build();
```

实现 `AKExpireHandler<Exception>` 接口可完全控制哪些异常触发凭据刷新。

<a id="客户端复用与资源释放"></a>

## 长期持有客户端

建议在应用生命周期内复用同一个 `OSSClient`，不要为每个请求创建和关闭客户端。凭据轮转后，插件会自动更新凭据，无需重建客户端。Spring Boot 应用参见 [Spring Boot 接入（推荐）](#spring-boot-接入推荐)。

普通 Java 应用可通过 `OssClientManager.getClient()` 获取共享客户端：

```java
import com.aliyun.kms.secretsmanager.plugin.oss2.v2.ProxyOSSV2Client;
import com.aliyun.kms.secretsmanager.plugin.v2.common.AliyunSDKSecretsManagerPluginsManager;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.transport.BinaryData;

public class OssClientManager {

    private static class Holder {
        private static final OSSClient CLIENT =
                ProxyOSSV2Client.newBuilder()
                        .region("<ossRegionId>")
                        .secretName("<secretName>")
                        .build();
    }

    public static OSSClient getClient() {
        return Holder.CLIENT;
    }

    public static void shutdown() throws Exception {
        AliyunSDKSecretsManagerPluginsManager.shutdown();
    }
}

class OssService {
    private final OSSClient ossClient = OssClientManager.getClient();

    public void upload(String bucket, String key) {
        ossClient.putObject(PutObjectRequest.newBuilder()
                .bucket(bucket)
                .key(key)
                .body(BinaryData.fromString("Hello OSS"))
                .build());
    }
}
```

## 资源释放

根据需要释放的资源范围选择关闭方法，无需依次调用：

| 使用场景 | 方法 | 释放范围 |
|---|---|---|
| 不再使用某个客户端 | `OSSClient.close()` | 关闭该客户端并注销其凭据更新器。 |
| 停用 OSS V2 插件 | `SecretsManagerOssV2PluginManager.destroy()` | 关闭插件持有的所有 OSS 客户端并停止插件的刷新执行器，保留进程共享的凭据缓存。 |
| 应用退出 | `AliyunSDKSecretsManagerPluginsManager.shutdown()` | 关闭仍注册的托管客户端，释放进程共享的凭据缓存及相关后台线程。 |

在上述单例示例中，应用退出时，等待所有请求完成后调用一次以下方法即可：

```java
OssClientManager.shutdown();
```