package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.sdk.service.oss2.exceptions.OperationException;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import org.junit.BeforeClass;
import org.junit.Test;
import org.slf4j.Logger;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/**
 * {@link OssV2PluginAKExpireHandler} 的单元测试：错误码识别与异常解包。
 */
public class OssV2PluginAKExpireHandlerTest {

    @BeforeClass
    public static void registerPluginLogger() {
        CommonLoggerTestSupport.register();
    }

    private static ServiceException serviceException(String code) {
        Map<String, String> errorFields = new HashMap<String, String>();
        errorFields.put("Code", code);
        return ServiceException.newBuilder()
                .statusCode(403)
                .errorFields(errorFields)
                .build();
    }

    private static ServiceException serviceException(int statusCode, String code, String message) {
        Map<String, String> errorFields = new HashMap<String, String>();
        if (code != null) {
            errorFields.put("Code", code);
        }
        if (message != null) {
            errorFields.put("Message", message);
        }
        return ServiceException.newBuilder()
                .statusCode(statusCode)
                .errorFields(errorFields)
                .build();
    }

    @Test
    public void defaultConstructorContainsDefaultCode() {
        OssV2PluginAKExpireHandler handler = new OssV2PluginAKExpireHandler();
        assertEquals("InvalidAccessKeyId", handler.getAKExpireCode());
        assertTrue(handler.judgeAKExpire(serviceException("InvalidAccessKeyId")));
    }

    @Test
    public void additionalCodesNullUsesDefaults() {
        OssV2PluginAKExpireHandler handler = new OssV2PluginAKExpireHandler(null);
        assertTrue(handler.judgeAKExpire(serviceException("InvalidAccessKeyId")));
        assertFalse(handler.judgeAKExpire(serviceException("CustomExpired")));
    }

    @Test
    public void additionalCodesMatchCustomCode() {
        OssV2PluginAKExpireHandler handler =
                new OssV2PluginAKExpireHandler(new String[]{"CustomExpired"});
        assertTrue(handler.judgeAKExpire(serviceException("CustomExpired")));
        assertTrue(handler.judgeAKExpire(serviceException("InvalidAccessKeyId")));
        assertFalse(handler.judgeAKExpire(serviceException("Other")));
    }

    @Test
    public void judgeNullReturnsFalse() {
        assertFalse(new OssV2PluginAKExpireHandler().judgeAKExpire(null));
    }

    @Test
    public void judgeDirectServiceExceptionTrue() {
        assertTrue(new OssV2PluginAKExpireHandler()
                .judgeAKExpire(serviceException("InvalidAccessKeyId")));
    }

    @Test
    public void judgeUnknownCodeFalse() {
        assertFalse(new OssV2PluginAKExpireHandler()
                .judgeAKExpire(serviceException("AccessDenied")));
    }

    @Test
    public void judgeEmptyBody403BadErrorResponseTrue() {
        assertTrue(new OssV2PluginAKExpireHandler().judgeAKExpire(
                serviceException(403, "BadErrorResponse", "Empty body")));
    }

    @Test
    public void judgeEmptyBody403WithPartialBodyMessageTrue() {
        assertTrue(new OssV2PluginAKExpireHandler().judgeAKExpire(
                serviceException(403, "BadErrorResponse", "Empty body, part response body <x>")));
    }

    @Test
    public void judgeEmptyBody403V1MessageTrue() {
        assertTrue(new OssV2PluginAKExpireHandler().judgeAKExpire(serviceException(
                403, "Unknown", "No body in response, http status code 403")));
    }

    @Test
    public void judge403BadErrorResponseWithOtherMessageFalse() {
        assertFalse(new OssV2PluginAKExpireHandler().judgeAKExpire(
                serviceException(403, "BadErrorResponse", "Access denied")));
    }

    @Test
    public void judge403BadErrorResponseWithoutMessageFalse() {
        assertFalse(new OssV2PluginAKExpireHandler().judgeAKExpire(
                serviceException(403, "BadErrorResponse", null)));
    }

    @Test
    public void judgeEmptyBody500False() {
        assertFalse(new OssV2PluginAKExpireHandler().judgeAKExpire(
                serviceException(500, "BadErrorResponse", "Empty body")));
    }

    @Test
    public void judgeEmptyBody403WithParsedCodeFalse() {
        assertFalse(new OssV2PluginAKExpireHandler().judgeAKExpire(
                serviceException(403, "AccessDenied", "Empty body")));
    }

    @Test
    public void judgeOperationExceptionContainingServiceException() {
        OperationException error = new OperationException("PutObject",
                serviceException("InvalidAccessKeyId"));
        assertTrue(new OssV2PluginAKExpireHandler().judgeAKExpire(error));
    }

    @Test
    public void judgeOperationExceptionWithoutServiceExceptionFalse() {
        OperationException error = new OperationException("PutObject", new IOException("io"));
        assertFalse(new OssV2PluginAKExpireHandler().judgeAKExpire(error));
    }

    @Test
    public void judgeOperationExceptionWithNestedInvocationTargetException() {
        OperationException error = new OperationException("PutObject",
                new InvocationTargetException(serviceException("InvalidAccessKeyId")));
        assertTrue(new OssV2PluginAKExpireHandler().judgeAKExpire(error));
    }

    @Test
    public void judgeInvocationTargetException() {
        Exception error = new InvocationTargetException(serviceException("InvalidAccessKeyId"));
        assertTrue(new OssV2PluginAKExpireHandler().judgeAKExpire(error));
    }

    @Test
    public void judgeUndeclaredThrowableException() {
        Exception error = new UndeclaredThrowableException(
                serviceException("InvalidAccessKeyId"));
        assertTrue(new OssV2PluginAKExpireHandler().judgeAKExpire(error));
    }

    @Test
    public void judgeGenericCauseChain() {
        Exception error = new RuntimeException(new IOException(
                serviceException("InvalidAccessKeyId")));
        assertTrue(new OssV2PluginAKExpireHandler().judgeAKExpire(error));
    }

    @Test
    public void judgeGenericCauseChainWithoutServiceExceptionFalse() {
        assertFalse(new OssV2PluginAKExpireHandler()
                .judgeAKExpire(new RuntimeException(new IOException("io"))));
    }

    @Test
    public void getErrorCodeReadsServiceException() {
        assertEquals("InvalidAccessKeyId", new OssV2PluginAKExpireHandler()
                .getErrorCode(new OperationException("PutObject",
                        serviceException("InvalidAccessKeyId"))));
    }

    @Test
    public void getErrorCodeWithoutServiceExceptionReturnsEmpty() {
        assertEquals("", new OssV2PluginAKExpireHandler()
                .getErrorCode(new RuntimeException("boom")));
    }

    @Test
    public void findServiceExceptionNullReturnsNull() {
        assertNull(OssV2PluginAKExpireHandler.findServiceException(null));
    }

    @Test
    public void findServiceExceptionReturnsDirectServiceException() {
        ServiceException se = serviceException("InvalidAccessKeyId");
        assertSame(se, OssV2PluginAKExpireHandler.findServiceException(se));
    }

    @Test
    public void findServiceExceptionStopsOnCauseCycle() {
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b");
        a.initCause(b);
        b.initCause(a);

        assertNull(OssV2PluginAKExpireHandler.findServiceException(a));
        assertFalse(new OssV2PluginAKExpireHandler().judgeAKExpire(a));
    }

    @Test(timeout = 2000)
    public void findServiceExceptionStopsOnCauseCycleUnderOperationException() {
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b");
        a.initCause(b);
        b.initCause(a);

        assertNull(OssV2PluginAKExpireHandler.findServiceException(
                new OperationException("GetBucketInfo", a)));
    }

    @Test
    public void emptyBodyFallbackWarnsOncePerJvm() throws Exception {
        Field latch = OssV2PluginAKExpireHandler.class
                .getDeclaredField("EMPTY_BODY_FALLBACK_WARNING_LOGGED");
        latch.setAccessible(true);
        ((AtomicBoolean) latch.get(null)).set(false);

        final List<String> warnings = new ArrayList<String>();
        CommonLoggerTestSupport.register(mock(Logger.class, invocation -> {
            if ("warn".equals(invocation.getMethod().getName())) {
                warnings.add((String) invocation.getArgument(0));
            }
            return invocation.getMethod().getReturnType() == boolean.class ? Boolean.FALSE : null;
        }));
        try {
            OssV2PluginAKExpireHandler handler = new OssV2PluginAKExpireHandler();

            assertTrue(handler.judgeAKExpire(serviceException(403, "BadErrorResponse", "Empty body")));
            assertTrue(handler.judgeAKExpire(serviceException(403, "BadErrorResponse", "Empty body")));

            assertEquals("the heuristic must be announced exactly once", 1, warnings.size());
            assertTrue(warnings.get(0).startsWith("A 403 without a parseable OSS error body"));
        } finally {
            CommonLoggerTestSupport.register();
        }
    }
}