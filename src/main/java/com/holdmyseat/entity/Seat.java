package com.holdmyseat.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;

@Entity
@Table(name = "seats")
public class Seat {
    @Id
    private String id;
    private String seatRow;
    private int number;
    private String status;
    private BigDecimal price;

    protected Seat() {}

    public Seat(String id, String seatRow, int number, String status, BigDecimal price) {
        this.id = id;
        this.seatRow = seatRow;
        this.number = number;
        this.status = status;
        this.price = price;
    }

    public String getId() { return id; }
    public String getRow() { return seatRow; }
    public int getNumber() { return number; }
    public String getStatus() { return status; }
    public BigDecimal getPrice() { return price; }
    public void setStatus(String status) { this.status = status; }
}
