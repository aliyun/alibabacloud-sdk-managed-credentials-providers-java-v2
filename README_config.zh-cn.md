# 阿里云 SDK 托管凭据插件 V2 配置文件设置

使用 classpath 下的配置文件（`managed_credentials_providers.properties`）构建凭据插件：

## 凭据类型

### 1. 采用阿里云 ECS RAM Role 作为访问鉴权方式

```properties
# 访问凭据类型
credentials_type=ecs_ram_role
# ECS RAM Role 名称
credentials_role_name=<your role name>
# 关联的 KMS 服务地域
cache_client_region_id=[{"regionId":"<regionId>"}]
# 访问 KMS 实例网关时，使用如下配置
# cache_client_region_id=[{"regionId":"<regionId>","endpoint":"<you kms instanceId>.cryptoservice.kms.aliyuncs.com"}]
```

### 2. 采用阿里云 OIDC Role ARN 作为访问鉴权方式

```properties
# 访问凭据类型
credentials_type=oidc_role_arn
# 角色 ARN（可选，不填则使用阿里云默认凭据链）
credentials_role_arn=<role arn>
# OIDC 提供者 ARN（可选，不填则使用阿里云默认凭据链）
credentials_oidc_provider_arn=<oidc provider arn>
# OIDC 令牌文件路径（可选，不填则使用阿里云默认凭据链）
credentials_oidc_token_file_path=<oidc token file path>
# 关联的 KMS 服务地域
cache_client_region_id=[{"regionId":"<regionId>"}]
# 访问 KMS 实例网关时，使用如下配置
# cache_client_region_id=[{"regionId":"<regionId>","endpoint":"<you kms instanceId>.cryptoservice.kms.aliyuncs.com"}]
```

### 3. 采用云原生 ECS Instance Identity 作为访问鉴权方式

```properties
# 访问凭据类型
credentials_type=ecs_instance_identity
# AAP ARN
aap_arn=<aap arn>
# 关联的 KMS 服务地域
cache_client_region_id=[{"regionId":"<regionId>"}]
# 访问 KMS 实例网关时，使用如下配置
# cache_client_region_id=[{"regionId":"<regionId>","endpoint":"<you kms instanceId>.cryptoservice.kms.aliyuncs.com"}]
```

### 4. 采用云原生 ACK OIDC JWT 作为访问鉴权方式

```properties
# 访问凭据类型
credentials_type=ack_oidc_jwt
# AAP ARN
aap_arn=<aap arn>
# OIDC 令牌文件路径
token_path=<oidc token file path>
# 关联的 KMS 服务地域
cache_client_region_id=[{"regionId":"<regionId>"}]
# 访问 KMS 实例网关时，使用如下配置
# cache_client_region_id=[{"regionId":"<regionId>","endpoint":"<you kms instanceId>.cryptoservice.kms.aliyuncs.com"}]
```

### 5. 采用 Client Key 作为访问鉴权方式

```properties
# 访问凭据类型
credentials_type=client_key
# ClientKey 配置文件路径
client_key_private_key_path=<client key config path>
# ClientKey 密码环境变量名称（与 client_key_password_from_file_path 二选一）
client_key_password_from_env_variable=<env name>
# ClientKey 密码文件路径（与 client_key_password_from_env_variable 二选一）
client_key_password_from_file_path=<password file path>
# 关联的 KMS 服务地域
cache_client_region_id=[{"regionId":"<regionId>"}]
# 访问 KMS 实例网关时，使用如下配置
# cache_client_region_id=[{"regionId":"<regionId>","endpoint":"<you kms instanceId>.cryptoservice.kms.aliyuncs.com"}]
```