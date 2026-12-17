package com.aegis.gateway.admin.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("route_rule")
public class RouteRuleEntity {

    @Id
    private Long id;

    @Column("logical_model")
    private String logicalModel;

    @Column("strategy")
    private String strategy;

    @Column("primary_channel_ids")
    private String primaryChannelIds;

    @Column("fallback_channel_ids")
    private String fallbackChannelIds;

    @Column("timeout_ms")
    private Integer timeoutMs;

    @Column("enable_cache")
    private Integer enableCache;

    @Column("status")
    private Integer status;

    @Column("created_at")
    private LocalDateTime createdAt;

    @Column("updated_at")
    private LocalDateTime updatedAt;
}
