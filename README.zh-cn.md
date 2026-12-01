# Alibaba SDK 托管凭据插件 v2

Alibaba SDK 托管凭据插件 v2 帮助 Java 开发者更方便地利用托管在 Secrets Manager 的 RAM 凭据来访问阿里云服务。您可以通过 Maven 快速使用。

*其他语言版本: [English](README.md), [简体中文](README.zh-cn.md)*

## 特性

* 提供使用托管 RAM 凭据访问阿里云服务的简便方法
* 支持多种凭据类型：ECS RAM 角色、OIDC 角色 ARN、ECS 实例身份、ACK OIDC JWT、Client Key
* 自动刷新 RAM 凭据，无需中断应用程序
* 内置 KMS 共享网关支持，覆盖多 region

## 要求

* 您的凭据必须是托管 RAM 凭据
* Java 1.8 或更高版本
* Maven

## 背景

当您的应用程序通过阿里云 SDK 访问云服务时，访问凭证（Access Keys）被用于认证应用的身份。访问凭据在使用中存在一定的安全风险，可能会被恶意的开发人员或外部威胁所利用。

阿里云凭据管家提供了帮助降低风险的解决方案，允许企业和组织集中管理所有应用程序的访问凭据，允许在不中断应用程序的情况下自动或手动轮转或者更新这些凭据。托管在 Secrets Manager 的 Access Key 被称为[托管 RAM 凭据](https://help.aliyun.com/zh/kms/key-management-service/user-guide/manage-and-use-ram-secrets)。

使用凭据管家的更多优势，请参阅[凭据管家概述](https://help.aliyun.com/zh/kms/key-management-service/user-guide/secret-management-overview)。

## 客户端机制

应用程序引用托管 RAM 凭据（Access Key）的 **凭据名称**。

托管凭据插件定期从 Secrets Manager 获取由凭据名称代表的 Access Key，并提供给阿里云 SDK，应用则使用 SDK 访问阿里云开放 API。插件以指定的间隔（可配置）刷新缓存在内存中的 Access Key。

在某些情况下，缓存的访问凭据不再有效，这通常发生在管理员在凭据管家中执行紧急访问凭据轮转以响应泄漏事件时。使用无效访问凭据调用 OpenAPI 通常会导致与 API 错误代码对应的异常。如果相应的错误代码指示 AK 已过期，则托管凭据插件将立即刷新缓存的 Access Key，随后重试失败的 OpenAPI 调用。

如果使用过期 Access Key 调用某些云服务 API 返回的错误代码和上述所列错误码相异，应用开发人员则可以修改默认的错误重试行为。

## 安装

推荐通过 Maven Central 使用 Alibaba SDK 托管凭据插件 v2。

### 阿里云 OSS Java SDK（V2.0）托管凭据插件

```xml
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>alibabacloud-sdk-oss2-managed-credentials-provider-v2</artifactId>
<version>2.0.0</version>
</dependency>
```

详细用法见 [OSS v2 插件文档](./alibabacloud-sdk-managed-credentials-providers-v2/alibabacloud-oss2-java-sdk-managed-credentials-provider-v2/README.zh-cn.md)。

<a id="configuration"></a>

## 配置

所有插件共享配置文件 `managed_credentials_providers.properties`。全部凭据类型和配置项见[配置指南](./README_config.zh-cn.md)。推荐在生产环境使用云原生凭据（ECS 实例身份、ACK OIDC JWT）。

## 构建

您可以从 Github 检出代码通过下面的 Maven 命令进行构建：

```
mvn clean install -DskipTests -Dgpg.skip=true
```