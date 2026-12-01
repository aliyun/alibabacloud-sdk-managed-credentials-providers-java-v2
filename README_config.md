# Alibaba SDK Managed Credentials Providers V2 Configuration

Build the provider credentials with the configuration file (`managed_credentials_providers.properties`) on the classpath:

## Credential Types

### 1. ECS RAM Role

```properties
# the type of access credentials
credentials_type=ecs_ram_role
# ECS RAM Role name
credentials_role_name=<your role name>
# the region information
cache_client_region_id=[{"regionId":"<regionId>"}]
# When accessing KMS instance gateway, use the following configuration
# cache_client_region_id=[{"regionId":"<regionId>","endpoint":"<you kms instanceId>.cryptoservice.kms.aliyuncs.com"}]
```

### 2. OIDC Role ARN

```properties
# the type of access credentials
credentials_type=oidc_role_arn
# role arn (optional, if not set, the default Alibaba Cloud credential chain will be used)
credentials_role_arn=<role arn>
# OIDC provider arn (optional, if not set, the default Alibaba Cloud credential chain will be used)
credentials_oidc_provider_arn=<oidc provider arn>
# OIDC token file path (optional, if not set, the default Alibaba Cloud credential chain will be used)
credentials_oidc_token_file_path=<oidc token file path>
# the region information
cache_client_region_id=[{"regionId":"<regionId>"}]
# When accessing KMS instance gateway, use the following configuration
# cache_client_region_id=[{"regionId":"<regionId>","endpoint":"<you kms instanceId>.cryptoservice.kms.aliyuncs.com"}]
```

### 3. Cloud-native ECS Instance Identity

```properties
# the type of access credentials
credentials_type=ecs_instance_identity
# AAP ARN
aap_arn=<aap arn>
# the region information
cache_client_region_id=[{"regionId":"<regionId>"}]
# When accessing KMS instance gateway, use the following configuration
# cache_client_region_id=[{"regionId":"<regionId>","endpoint":"<you kms instanceId>.cryptoservice.kms.aliyuncs.com"}]
```

### 4. Cloud-native ACK OIDC JWT

```properties
# the type of access credentials
credentials_type=ack_oidc_jwt
# AAP ARN
aap_arn=<aap arn>
# OIDC token file path
token_path=<oidc token file path>
# the region information
cache_client_region_id=[{"regionId":"<regionId>"}]
# When accessing KMS instance gateway, use the following configuration
# cache_client_region_id=[{"regionId":"<regionId>","endpoint":"<you kms instanceId>.cryptoservice.kms.aliyuncs.com"}]
```

### 5. Client Key

```properties
# the type of access credentials
credentials_type=client_key
# ClientKey config file path
client_key_private_key_path=<client key config path>
# ClientKey password environment variable name (choose one with client_key_password_from_file_path)
client_key_password_from_env_variable=<env name>
# ClientKey password file path (choose one with client_key_password_from_env_variable)
client_key_password_from_file_path=<password file path>
# the region information
cache_client_region_id=[{"regionId":"<regionId>"}]
# When accessing KMS instance gateway, use the following configuration
# cache_client_region_id=[{"regionId":"<regionId>","endpoint":"<you kms instanceId>.cryptoservice.kms.aliyuncs.com"}]
```