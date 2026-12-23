package com.meridian.backend.service;

import com.meridian.backend.model.Portfolio;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.PortfolioRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/** Finds the portfolio of a user, and locks it for anything that changes money or shares. */
@Component
class PortfolioAccess {

    private static final BigDecimal STARTING_CASH = new BigDecimal("10000.00");

    private final PortfolioRepository portfolioRepository;

    PortfolioAccess(PortfolioRepository portfolioRepository) {
        this.portfolioRepository = portfolioRepository;
    }

    // Normally every user already has a portfolio (AuthService creates one at
    // registration) — this fallback just guards against edge cases, e.g. a
    // user created before this feature existed.
    Portfolio getOrCreate(User user) {
        return portfolioRepository.findByUserId(user.getId())
                .orElseGet(() -> portfolioRepository.save(new Portfolio(user, STARTING_CASH)));
    }

    // Same as getOrCreate, but takes a row lock held until the
    // surrounding transaction ends — use this in anything that writes money
    // or shares. See PortfolioRepository.findByUserIdForUpdate.
    Portfolio lock(User user) {
        return portfolioRepository.findByUserIdForUpdate(user.getId())
                .orElseGet(() -> portfolioRepository.save(new Portfolio(user, STARTING_CASH)));
    }
}
