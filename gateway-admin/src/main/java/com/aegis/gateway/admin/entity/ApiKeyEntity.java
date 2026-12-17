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
@Table("api_key")
public class ApiKeyEntity {

    @Id
    private Long id;

    @Column("tenant_id")
    private Long tenantId;

    @Column("key_hash")
    private String keyHash;

    @Column("key_prefix")
    private String keyPrefix;

    @Column("allowed_models")
    private String allowedModels;

    @Column("expire_at")
    private LocalDateTime expireAt;

    @Column("status")
    private Integer status;

    @Column("created_at")
    private LocalDateTime createdAt;
}
