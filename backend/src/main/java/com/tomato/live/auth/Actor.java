package com.tomato.live.auth;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "actors")
public class Actor {

    @Id
    @Column(length = 64)
    private String id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Role role;

    @Column(nullable = false, unique = true, length = 255)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(nullable = false, length = 160)
    private String name;

    private Double lat;

    private Double lng;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Actor() {}

    public Actor(String id, Role role, String email, String passwordHash, String name, Double lat, Double lng, Instant createdAt) {
        this.id = id;
        this.role = role;
        this.email = email;
        this.passwordHash = passwordHash;
        this.name = name;
        this.lat = lat;
        this.lng = lng;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public Role getRole() { return role; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getName() { return name; }
    public Double getLat() { return lat; }
    public Double getLng() { return lng; }
    public Instant getCreatedAt() { return createdAt; }
}
