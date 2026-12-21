package com.tomato.live.auth;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "riders")
public class Rider {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "max_capacity", nullable = false)
    private int maxCapacity;

    @Column(name = "active_orders", nullable = false)
    private int activeOrders;

    @Column(name = "last_lat")
    private Double lastLat;

    @Column(name = "last_lng")
    private Double lastLng;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "is_online", nullable = false)
    private boolean online;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Rider() {}

    public Rider(String id, int maxCapacity, Instant now) {
        this.id = id;
        this.maxCapacity = maxCapacity;
        this.activeOrders = 0;
        this.online = false; // Riders start OFFLINE until their first location ping
        this.updatedAt = now;
    }

    public String getId() { return id; }
    public int getMaxCapacity() { return maxCapacity; }
    public int getActiveOrders() { return activeOrders; }
    public Double getLastLat() { return lastLat; }
    public Double getLastLng() { return lastLng; }
    public Instant getLastSeenAt() { return lastSeenAt; }
    public boolean isOnline() { return online; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void setActiveOrders(int activeOrders) { this.activeOrders = activeOrders; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
