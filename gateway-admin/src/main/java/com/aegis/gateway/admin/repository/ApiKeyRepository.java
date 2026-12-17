package com.aegis.gateway.admin.repository;

import com.aegis.gateway.admin.entity.ApiKeyEntity;
import org.springframework.data.r2dbc.repository.R2dbcRepository;
import reactor.core.publisher.Flux;

public interface ApiKeyRepository extends R2dbcRepository<ApiKeyEntity, Long> {
    Flux<ApiKeyEntity> findByStatus(Integer status);
}
