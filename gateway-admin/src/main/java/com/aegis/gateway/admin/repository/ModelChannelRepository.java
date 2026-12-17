package com.aegis.gateway.admin.repository;

import com.aegis.gateway.admin.entity.ModelChannelEntity;
import org.springframework.data.r2dbc.repository.R2dbcRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public interface ModelChannelRepository extends R2dbcRepository<ModelChannelEntity, Long> {
    Flux<ModelChannelEntity> findByStatus(Integer status);
    Mono<ModelChannelEntity> findByChannelName(String channelName);
}
