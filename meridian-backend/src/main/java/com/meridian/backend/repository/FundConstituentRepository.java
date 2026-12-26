package com.meridian.backend.repository;

import com.meridian.backend.model.FundConstituent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface FundConstituentRepository extends JpaRepository<FundConstituent, Long> {

    /** The latest date anyone published a list for this fund, or empty if nobody has. */
    @Query("select max(c.asOf) from FundConstituent c where c.fund.symbol = :symbol")
    Optional<LocalDate> latestAsOf(@Param("symbol") String symbol);

    /**
     * One fund's list as published on one date.
     *
     * <p>Dated rather than "most recent row per company", because mixing a company's weight from
     * March with another's from September produces a list that was never true at any moment.
     */
    @Query("""
            select c from FundConstituent c
            join fetch c.holding
            where c.fund.symbol = :symbol and c.asOf = :asOf
            order by c.weight desc
            """)
    List<FundConstituent> publishedOn(@Param("symbol") String symbol, @Param("asOf") LocalDate asOf);
}
