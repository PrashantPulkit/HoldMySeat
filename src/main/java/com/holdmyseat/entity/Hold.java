package com.holdmyseat.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;

@Entity
@Table(name = "holds")
public class Hold {
    @Id
    private String id;
    private String userId;
    private Instant expiresAt;

    @ElementCollection(fetch = FetchType.EAGER)
    private List<String> seatIds = new ArrayList<>();

    protected Hold() {}

    public Hold(String id, String userId, Instant expiresAt, List<String> seatIds) {
        this.id = id;
        this.userId = userId;
        this.expiresAt = expiresAt;
        this.seatIds = new ArrayList<>(seatIds);
    }

    public String getId() { return id; }
    public String getUserId() { return userId; }
    public Instant getExpiresAt() { return expiresAt; }
    public List<String> getSeatIds() { return seatIds; }
}
