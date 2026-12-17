package com.aegis.gateway.core;

import com.aegis.gateway.admin.controller.AdminManagementController;
import com.aegis.gateway.core.config.DynamicConfigSyncService;
import com.aegis.gateway.core.observability.AsyncCallEventPublisher;
import com.aegis.gateway.observability.sink.CallLogBatchWriter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest(
        classes = AegisGatewayApplication.class,
        properties = {
                "aegis.gateway.persistence.enabled=true",
                "aegis.gateway.observability.kafka-enabled=false",
                "aegis.gateway.rate-limit.mode=memory"
        }
)
class GatewayContextLoadTest {

    @Autowired
    private AsyncCallEventPublisher eventPublisher;

    @Autowired
    private CallLogBatchWriter callLogBatchWriter;

    @Autowired
    private DynamicConfigSyncService dynamicConfigSyncService;

    @Autowired
    private AdminManagementController adminManagementController;

    @Test
    void contextLoadsAllCoreAdminAndObservabilityBeans() {
        assertNotNull(eventPublisher);
        assertNotNull(callLogBatchWriter);
        assertNotNull(dynamicConfigSyncService);
        assertNotNull(adminManagementController);
    }
}
