# Alibaba SDK Managed Credentials Providers v2 for Java

Alibaba SDK Managed Credentials Providers v2 helps Java developers easily access Alibaba Cloud services using managed RAM credentials stored in Secrets Manager. You can get started in minutes using Maven.

Read this in other languages: [English](README.md), [简体中文](README.zh-cn.md)

## Features

* Provides an easy way to access Alibaba Cloud Services using managed RAM credentials
* Supports multiple credential types: ECS RAM Role, OIDC Role ARN, ECS Instance Identity, ACK OIDC JWT, and Client Key
* Automatically refreshes RAM credentials without interrupting applications

## Requirements

* Your secret must be a managed RAM credential
* Java 1.8 or later
* Maven

## Background

When applications use Alibaba Cloud SDK to call Alibaba Cloud Open APIs, access keys are traditionally used to authenticate to the cloud service. While access keys are easy to use, they present security risks that could be leveraged by adversarial developers or external threats.

Alibaba Cloud Secrets Manager is a solution that helps mitigate the risks by allowing organizations to centrally manage access keys for all applications, allowing automatic or manual rotation without interrupting the applications. The managed access keys in Secrets Manager are called [Managed RAM Credentials](https://www.alibabacloud.com/help/en/kms/key-management-service/user-guide/manage-and-use-ram-secrets).

For more advantages of using Secrets Manager, refer to [Secrets Manager Overview](https://www.alibabacloud.com/help/en/kms/key-management-service/user-guide/secret-management-overview).

## Client Mechanism

Applications use the access key that is managed by Secrets Manager via the **Secret Name** representing the access key.

The Managed Credentials Provider periodically obtains the Access Key represented by the secret name and supplies it to Alibaba Cloud SDK when accessing Alibaba Cloud Open APIs. The provider normally refreshes the locally cached access key at a specified interval, which is configurable.

However, there are circumstances where the cached access key is no longer valid, which typically happens when emergent access key rotation is performed by administrators in Secrets Manager to respond to a leakage incident. Using an invalid access key to call Open APIs usually results in an exception that corresponds to an API error code. The Managed Credentials Provider will immediately refresh the cached access key and retry the failed Open API if the corresponding error code indicates AK expiration.

Application developers can override or extend this behavior for specific cloud services if the APIs return other error codes for using expired access keys.

## Installation

The recommended way to use the Alibaba SDK Managed Credentials Providers v2 for Java is to consume it from Maven Central.

### Alibaba OSS Java SDK (V2.0) Managed Credentials Provider

```xml
<dependency>
    <groupId>com.aliyun</groupId>
    <artifactId>alibabacloud-sdk-oss2-managed-credentials-provider-v2</artifactId>
    <version>2.0.0</version>
</dependency>
```

See [OSS v2 Plugin Documentation](./alibabacloud-sdk-managed-credentials-providers-v2/alibabacloud-oss2-java-sdk-managed-credentials-provider-v2/README.md) for detailed usage.

## Configuration

All providers share a common configuration file `managed_credentials_providers.properties`. See the [configuration guide](./README_config.md) for all supported credential types and options. Cloud-native credentials (ECS Instance Identity, ACK OIDC JWT) are recommended for production.

## Build

Once you check out the code from GitHub, you can build it using Maven:

```
mvn clean install -DskipTests -Dgpg.skip=true
```