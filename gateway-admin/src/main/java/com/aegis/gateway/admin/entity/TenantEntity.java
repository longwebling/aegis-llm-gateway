package com.aegis.gateway.admin.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("tenant")
public class TenantEntity {

    @Id
    private Long id;

    @Column("name")
    private String name;

    @Column("status")
    private Integer status;

    @Column("rpm_limit")
    private Integer rpmLimit;

    @Column("tpm_limit")
    private Long tpmLimit;

    @Column("monthly_budget")
    private BigDecimal monthlyBudget;

    @Column("created_at")
    private LocalDateTime createdAt;

    @Column("updated_at")
    private LocalDateTime updatedAt;
}
