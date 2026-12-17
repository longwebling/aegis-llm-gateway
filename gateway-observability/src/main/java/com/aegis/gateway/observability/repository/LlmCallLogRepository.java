package com.aegis.gateway.observability.repository;

import com.aegis.gateway.observability.entity.LlmCallLogEntity;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.r2dbc.repository.R2dbcRepository;
import reactor.core.publisher.Flux;

public interface LlmCallLogRepository extends R2dbcRepository<LlmCallLogEntity, Long> {

    @Query("SELECT * FROM llm_call_log ORDER BY id DESC LIMIT :limit")
    Flux<LlmCallLogEntity> findRecent(int limit);

    @Query("SELECT * FROM llm_call_log WHERE tenant_id = :tenantId ORDER BY id DESC LIMIT :limit")
    Flux<LlmCallLogEntity> findRecentByTenant(Long tenantId, int limit);
}
