package com.asbg.backend.domain.slot.repository;

import java.time.LocalDate;

// 날짜별 집계 쿼리 결과 한 줄을 담는 인터페이스입니다.
// 메서드 이름이 쿼리의 별칭(AS date, AS available)과 같아야 값이 채워집니다.
public interface DateAvailability {
    LocalDate getDate();

    Boolean getAvailable();
}
