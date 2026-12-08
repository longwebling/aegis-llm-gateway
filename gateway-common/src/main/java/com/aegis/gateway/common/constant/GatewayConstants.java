package com.aegis.gateway.common.constant;

public final class GatewayConstants {

    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    public static final String TRACE_ID_ATTR = "aegis.traceId";
    public static final String TENANT_ATTR = "aegis.tenant";
    public static final String NO_CACHE_HEADER = "X-Aegis-No-Cache";
    public static final String CACHE_STATUS_HEADER = "X-Aegis-Cache";
    public static final String SSE_DONE = "[DONE]";

    private GatewayConstants() {
    }
}
