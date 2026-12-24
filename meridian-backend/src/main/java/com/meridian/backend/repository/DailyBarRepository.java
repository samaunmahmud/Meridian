package com.meridian.backend.repository;

import com.meridian.backend.model.DailyBar;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface DailyBarRepository extends JpaRepository<DailyBar, Long> {

    Optional<DailyBar> findByTickerIdAndTradingDay(Long tickerId, LocalDate tradingDay);

    /** The newest {@code pageable.getPageSize()} days, newest first. */
    List<DailyBar> findByTickerIdOrderByTradingDayDesc(Long tickerId, Pageable pageable);

    /** Every recorded day, oldest first: what the behaviour report walks through. */
    List<DailyBar> findByTickerIdOrderByTradingDayAsc(Long tickerId);
}
