package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.OssV2PluginCredentialsProvider;
import com.aliyun.sdk.service.oss2.credentials.Credentials;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * {@link OssV2PluginCredentialsProvider} 的单元测试。
 */
public class OssV2PluginCredentialsProviderTest {

    @Test
    public void testConstructorStoresCredentials() {
        Credentials creds = new Credentials("test-ak", "test-sk");
        OssV2PluginCredentialsProvider provider = new OssV2PluginCredentialsProvider(creds);
        assertSame(creds, provider.getCredentials());
    }

    @Test
    public void testGetCredentials() {
        Credentials creds = new Credentials("ak-id", "ak-secret");
        OssV2PluginCredentialsProvider provider = new OssV2PluginCredentialsProvider(creds);
        assertEquals("ak-id", provider.getCredentials().accessKeyId());
        assertEquals("ak-secret", provider.getCredentials().accessKeySecret());
    }

    @Test
    public void testSetCredentialsUpdatesValue() {
        Credentials original = new Credentials("old-ak", "old-sk");
        OssV2PluginCredentialsProvider provider = new OssV2PluginCredentialsProvider(original);

        Credentials updated = new Credentials("new-ak", "new-sk");
        provider.setCredentials(updated);

        assertSame(updated, provider.getCredentials());
        assertEquals("new-ak", provider.getCredentials().accessKeyId());
        assertEquals("new-sk", provider.getCredentials().accessKeySecret());
    }

    @Test
    public void testSetCredentialsMultipleUpdates() {
        Credentials first = new Credentials("first-ak", "first-sk");
        OssV2PluginCredentialsProvider provider = new OssV2PluginCredentialsProvider(first);

        for (int i = 0; i < 10; i++) {
            Credentials next = new Credentials("ak-" + i, "sk-" + i);
            provider.setCredentials(next);
            assertSame(next, provider.getCredentials());
        }
    }

    @Test
    public void setCredentialsAcceptsNull() {
        OssV2PluginCredentialsProvider provider =
                new OssV2PluginCredentialsProvider(new Credentials("ak", "sk"));

        provider.setCredentials(null);

        assertNull(provider.getCredentials());
    }
}