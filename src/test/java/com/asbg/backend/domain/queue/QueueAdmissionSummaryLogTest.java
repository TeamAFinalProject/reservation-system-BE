package com.asbg.backend.domain.queue;

import com.asbg.backend.domain.queue.repository.QueueRepository;
import com.asbg.backend.domain.queue.service.QueueAdmissionScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class QueueAdmissionSummaryLogTest {

    private QueueRepository queue;
    private QueueAdmissionScheduler scheduler;

    @BeforeEach
    void setUp() {
        queue = mock(QueueRepository.class);
        scheduler = new QueueAdmissionScheduler(queue, 3, Duration.ofMinutes(5), Duration.ofMinutes(10));
    }

    // ============== 테스트 ==============

    @Test
    @DisplayName("대기자가 없어도 요약 로그를 남긴다")
    void logsSummaryEvenWhenIdle(CapturedOutput output) {
        // given
        when(queue.admit(anyInt(), any(), any(), any())).thenReturn(new QueueRepository.AdmitResult(0, 0));
        scheduler.admitWaitingMembers();
        scheduler.admitWaitingMembers();

        // when
        scheduler.logSummary();

        // then
        assertThat(output).contains("입장 처리 요약: 최근 1분 실행 2회, 입장 0명, 만료 정리 0명, 실패 0회");
    }

    @Test
    @DisplayName("입장, 만료 정리, 실패 횟수를 합산해 요약한다")
    void summarizesAdmissionsExpirationsAndFailures(CapturedOutput output) {
        // given
        when(queue.admit(anyInt(), any(), any(), any()))
                .thenReturn(new QueueRepository.AdmitResult(3, 1))
                .thenReturn(new QueueRepository.AdmitResult(2, 0))
                .thenThrow(new QueryTimeoutException("Valkey 응답 지연"));
        scheduler.admitWaitingMembers();
        scheduler.admitWaitingMembers();
        scheduler.admitWaitingMembers();

        // when
        scheduler.logSummary();

        // then
        assertThat(output).contains("입장 처리 요약: 최근 1분 실행 3회, 입장 5명, 만료 정리 1명, 실패 1회");
    }

    @Test
    @DisplayName("요약 후 집계를 0으로 되돌린다")
    void resetsCountsAfterSummary(CapturedOutput output) {
        // given
        when(queue.admit(anyInt(), any(), any(), any())).thenReturn(new QueueRepository.AdmitResult(2, 0));
        scheduler.admitWaitingMembers();
        scheduler.logSummary();

        // when
        scheduler.logSummary();

        // then
        assertThat(output).contains("입장 처리 요약: 최근 1분 실행 0회, 입장 0명, 만료 정리 0명, 실패 0회");
    }
}
