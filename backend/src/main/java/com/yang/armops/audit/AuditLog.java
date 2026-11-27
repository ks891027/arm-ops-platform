package com.yang.armops.audit;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "audit_logs")
@Getter
@Setter
@NoArgsConstructor
public class AuditLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long actorId;

    private String actorEmail;

    private String action;

    private String targetType;

    private String targetId;

    private String detail;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;
}
