package com.meridian.backend;

import com.meridian.backend.dto.ConcentrationResponse;
import com.meridian.backend.model.FundConstituent;
import com.meridian.backend.model.Holding;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.FundConstituentRepository;
import com.meridian.backend.service.ConcentrationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** Reading a portfolio through the funds in it, against the real database. */
class ConcentrationTest extends IntegrationTestBase {

    @Autowired private ConcentrationService concentration;
    @Autowired private FundConstituentRepository constituents;

    private Ticker newFund(String price) {
        Ticker fund = newTicker(price);
        fund.setFund(true);
        return tickerRepository.save(fund);
    }

    private void hold(User user, Ticker ticker, String quantity) {
        holdingRepository.save(new Holding(portfolioOf(user), ticker, new BigDecimal(quantity), BigDecimal.ONE));
    }

    private void inside(Ticker fund, Ticker company, String weight, LocalDate asOf) {
        constituents.save(new FundConstituent(fund, company, new BigDecimal(weight), asOf, "A test list", Instant.now()));
    }

    @Test
    void aShareBoughtOnItsOwnAndHeldAgainInsideAFundIsReportedOnce() {
        User user = newUser("0");
        Ticker fund = newFund("100");
        Ticker chip = newTicker("100");
        inside(fund, chip, "0.200000", LocalDate.of(2026, 11, 28));
        hold(user, fund, "10");   // $1000
        hold(user, chip, "10");   // $1000

        ConcentrationResponse look = concentration.look(user);

        ConcentrationResponse.Exposure biggest = look.exposures().get(0);
        assertThat(biggest.symbol()).isEqualTo(chip.getSymbol());
        assertThat(biggest.twice()).isTrue();
        assertThat(biggest.direct()).isEqualByComparingTo("1000.00");
        assertThat(biggest.inside()).isEqualByComparingTo("200.00");
        // 1200 of 2000, not the 50% the position list shows.
        assertThat(biggest.share()).isEqualByComparingTo("60.00");
        assertThat(look.finding()).contains("directly and again inside a fund");
        // The headline stands alone for anything reading the API rather than the screen, so it
        // carries the range as well as the finding.
        assertThat(look.headline()).contains("behaves like").contains("directly and again inside a fund");
    }

    @Test
    void aFundWithNoConstituentsLoadedIsNotReportedAsOneLargeCompany() {
        User user = newUser("0");
        Ticker fund = newFund("100");
        Ticker chip = newTicker("100");
        hold(user, fund, "90");   // $9000, nothing on record for it
        hold(user, chip, "10");   // $1000

        ConcentrationResponse look = concentration.look(user);

        // The failure this guards against: announcing a broad index fund as a 90% concentrated bet.
        assertThat(look.exposures()).extracting(ConcentrationResponse.Exposure::symbol)
                .containsExactly(chip.getSymbol());
        assertThat(look.unattributed()).isEqualByComparingTo("90.00");
        assertThat(look.certain()).isFalse();
        assertThat(look.funds()).singleElement()
                .satisfies(cover -> {
                    assertThat(cover.companies()).isZero();
                    assertThat(cover.asOf()).isNull();
                    assertThat(cover.covered()).isEqualByComparingTo("0.00");
                });
    }

    @Test
    void theRangeClosesOnlyWhenTheFundIsFullyAccountedFor() {
        User user = newUser("0");
        Ticker fund = newFund("100");
        Ticker a = newTicker("1");
        Ticker b = newTicker("1");
        LocalDate asOf = LocalDate.of(2026, 11, 28);
        inside(fund, a, "0.600000", asOf);
        inside(fund, b, "0.400000", asOf);
        hold(user, fund, "10");

        ConcentrationResponse look = concentration.look(user);

        assertThat(look.certain()).isTrue();
        assertThat(look.unattributed()).isEqualByComparingTo("0.00");
        // 1 / (0.36 + 0.16) = 1.923...
        assertThat(look.holdsAtLeast()).isEqualByComparingTo("1.92");
        assertThat(look.holdsAtMost()).isEqualByComparingTo("1.92");
    }

    @Test
    void onlyOnePublicationDateIsEverMixedTogether() {
        User user = newUser("0");
        Ticker fund = newFund("100");
        Ticker a = newTicker("1");
        Ticker b = newTicker("1");
        LocalDate march = LocalDate.of(2026, 3, 1);
        LocalDate september = LocalDate.of(2026, 9, 1);
        inside(fund, a, "0.500000", march);
        inside(fund, b, "0.300000", march);
        inside(fund, a, "0.100000", september);
        hold(user, fund, "10");

        ConcentrationResponse look = concentration.look(user);

        // September's list is the one published most recently, and it says 10%. Carrying March's
        // 30% for the other company alongside it would describe a fund that never existed.
        assertThat(look.funds()).singleElement().satisfies(cover -> {
            assertThat(cover.asOf()).isEqualTo(september);
            assertThat(cover.companies()).isEqualTo(1);
            assertThat(cover.covered()).isEqualByComparingTo("10.00");
        });
        assertThat(look.exposures()).singleElement()
                .satisfies(e -> assertThat(e.share()).isEqualByComparingTo("10.00"));
        assertThat(look.unattributed()).isEqualByComparingTo("90.00");
    }

    @Test
    void anAccountHoldingNothingSaysSoRatherThanDividingByZero() {
        ConcentrationResponse look = concentration.look(newUser("5000"));

        assertThat(look.positions()).isZero();
        assertThat(look.invested()).isEqualByComparingTo("0.00");
        assertThat(look.exposures()).isEmpty();
        assertThat(look.finding()).isNull();
        assertThat(look.headline()).contains("nothing to see through");
    }

    @Test
    void cashIsNotCountedAsAHolding() {
        User user = newUser("9000");
        Ticker only = newTicker("100");
        hold(user, only, "10");

        ConcentrationResponse look = concentration.look(user);

        // The invested money is the denominator. Were the 9000 of cash in it, this would read 10%.
        assertThat(look.invested()).isEqualByComparingTo("1000.00");
        assertThat(look.exposures()).singleElement()
                .satisfies(e -> assertThat(e.share()).isEqualByComparingTo("100.00"));
    }

    @Test
    void twoFundsHeldTogetherAreReportedAsSharingWhatTheyShare() {
        User user = newUser("0");
        Ticker one = newFund("100");
        Ticker other = newFund("100");
        Ticker chip = newTicker("1");
        LocalDate asOf = LocalDate.of(2026, 11, 28);
        inside(one, chip, "0.080000", asOf);
        inside(other, chip, "0.120000", asOf);
        hold(user, one, "5");
        hold(user, other, "5");

        ConcentrationResponse look = concentration.look(user);

        assertThat(look.overlaps()).singleElement()
                .satisfies(o -> assertThat(o.atLeastShared()).isEqualByComparingTo("8.00"));
    }
}
