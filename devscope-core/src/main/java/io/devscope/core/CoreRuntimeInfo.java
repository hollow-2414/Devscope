package io.devscope.core;

import io.devscope.api.DevScopeVersion;

/**
 * Stage 0 module boundary anchor for {@code devscope-core}.
 */
public final class CoreRuntimeInfo {

    public static final String MODULE_NAME = "devscope-core";

    private CoreRuntimeInfo() {
    }

    public static String apiVersion() {
        return DevScopeVersion.API_VERSION;
    }

    public static String javaSpecificationVersion() {
        return System.getProperty("java.specification.version", "unknown");
    }
}
