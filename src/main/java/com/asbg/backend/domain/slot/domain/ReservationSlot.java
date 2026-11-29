package com.asbg.backend.domain.slot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDateTime;

@Entity
@Table(name = "reservation_slot")

public class ReservationSlot {
    @Id 
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column (name = "slot_id")
    private Long slotId;

    @Column(name = "start_at", nullable = false)
    private LocalDateTime startAt;

    @Column (name = "end_at", nullable = false)
    private LocalDateTime endAt;

    @Column (nullable = false)
    private Integer capacity;

    @ColumnDefault("true")
    @Column(name = "is_available", nullable = false)
    private Boolean isAvailable;

    protected ReservationSlot(){
        
    }

    public ReservationSlot(LocalDateTime startAt, LocalDateTime endAt, Integer capacity, Boolean isAvailable) {
        this.startAt = startAt;
        this.endAt = endAt;
        this.capacity = capacity;
        this.isAvailable = isAvailable;
    }

    public Long getSlotId(){
        return slotId;
    }

    public LocalDateTime getStartAt(){
        return startAt;
    }

    public LocalDateTime getEndAt(){
        return endAt;
    }

    public Integer getCapacity(){
        return capacity;
    }

    public boolean isAvailable(){
        return isAvailable;
    }

}
