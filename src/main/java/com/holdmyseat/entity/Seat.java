package com.holdmyseat.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;

@Entity
@Table(name = "seats")
public class Seat {
    @Id
    private String id;
    private String sourceId;
    private String seatRow;
    private int number;
    private String status;
    private BigDecimal price;

    protected Seat() {}

    public Seat(String id, String seatRow, int number, String status, BigDecimal price) {
        this(id, id, seatRow, number, status, price);
    }

    public Seat(String id, String sourceId, String seatRow, int number, String status, BigDecimal price) {
        this.id = id;
        this.sourceId = sourceId;
        this.seatRow = seatRow;
        this.number = number;
        this.status = status;
        this.price = price;
    }

    public String getId() { return id; }
    public String getSourceId() { return sourceId; }
    public String getRow() { return seatRow; }
    public int getNumber() { return number; }
    public String getStatus() { return status; }
    public BigDecimal getPrice() { return price; }
    public void setSourceId(String sourceId) { this.sourceId = sourceId; }
    public void setRow(String seatRow) { this.seatRow = seatRow; }
    public void setNumber(int number) { this.number = number; }
    public void setStatus(String status) { this.status = status; }
    public void setPrice(BigDecimal price) { this.price = price; }
}
