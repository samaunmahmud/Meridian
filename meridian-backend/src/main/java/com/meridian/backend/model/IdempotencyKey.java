package com.meridian.backend.model;

import jakarta.persistence.*;
import java.time.Instant;

// One finished request that moved money, and the answer it got. See IdempotencyService.
@Entity
@Table(
        name = "idempotency_keys",
        uniqueConstraints = @UniqueConstraint(name = "uk_idempotency_keys_user_key", columnNames = {"user_id", "key_hash"}),
        indexes = @Index(name = "idx_idempotency_keys_created", columnList = "created_at")
)
public class IdempotencyKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "key_hash", nullable = false, length = 64)
    private String keyHash;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(nullable = false, length = 4000)
    private String response;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public IdempotencyKey() {
    }

    public IdempotencyKey(User user, String keyHash, String requestHash, String response, Instant createdAt) {
        this.user = user;
        this.keyHash = keyHash;
        this.requestHash = requestHash;
        this.response = response;
        this.createdAt = createdAt;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public String getResponse() {
        return response;
    }
}
