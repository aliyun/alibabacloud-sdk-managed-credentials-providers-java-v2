package com.aliyun.kms.secretsmanager.plugin.v2.common.utils;

public class StringUtils {

    private StringUtils() {
    }

    public static boolean isEmpty(final CharSequence cs) {
        return cs == null || cs.length() == 0;
    }
}