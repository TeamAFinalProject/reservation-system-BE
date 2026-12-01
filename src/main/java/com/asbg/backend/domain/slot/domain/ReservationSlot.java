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

    // 정원이 차면 예약 마감으로 표시합니다. (취소로 자리가 나면 취소 쪽에서 다시 열어야 합니다)
    public void close(){
        this.isAvailable = false;
    }

    // 취소로 자리가 나면 다시 예약을 받도록 엽니다.
    public void reopen(){ this.isAvailable = true; }
}
