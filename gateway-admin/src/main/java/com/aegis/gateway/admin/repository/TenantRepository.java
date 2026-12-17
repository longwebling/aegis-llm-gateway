package com.aegis.gateway.admin.repository;

import com.aegis.gateway.admin.entity.TenantEntity;
import org.springframework.data.r2dbc.repository.R2dbcRepository;
import reactor.core.publisher.Flux;

public interface TenantRepository extends R2dbcRepository<TenantEntity, Long> {
    Flux<TenantEntity> findByStatus(Integer status);
}
