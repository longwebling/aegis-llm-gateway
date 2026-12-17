package com.aegis.gateway.admin.repository;

import com.aegis.gateway.admin.entity.RouteRuleEntity;
import org.springframework.data.r2dbc.repository.R2dbcRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public interface RouteRuleRepository extends R2dbcRepository<RouteRuleEntity, Long> {
    Flux<RouteRuleEntity> findByStatus(Integer status);
    Mono<RouteRuleEntity> findByLogicalModel(String logicalModel);
}
