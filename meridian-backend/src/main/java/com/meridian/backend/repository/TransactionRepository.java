package com.meridian.backend.repository;

import com.meridian.backend.model.Transaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;

public interface TransactionRepository extends JpaRepository<Transaction, Long> {
    List<Transaction> findByPortfolioIdOrderByCreatedAtDesc(Long portfolioId);

    interface CurrencyTotal {
        String getCurrency();
        BigDecimal getAmount();
        long getEntries();
    }

    /** What the history adds up to in each currency. */
    @Query("select t.currency as currency, sum(t.amount) as amount, count(t) as entries "
            + "from Transaction t where t.portfolio.id = :portfolioId group by t.currency")
    List<CurrencyTotal> totalsByCurrency(@Param("portfolioId") Long portfolioId);
}
