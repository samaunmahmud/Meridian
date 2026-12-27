package com.meridian.backend;

import com.meridian.backend.dto.LabRequest;
import com.meridian.backend.dto.LabResponse;
import com.meridian.backend.dto.LabResponse.Verdict;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.exception.TickerNotFoundException;
import com.meridian.backend.market.MarketCalendar;
import com.meridian.backend.model.DailyBar;
import com.meridian.backend.model.Ticker;
import com.meridian.backend.repository.DailyBarRepository;
import com.meridian.backend.service.StrategyLabService;
import com.meridian.backend.service.lab.Rule.Family;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Where the strategy lab's prices come from, and what it will not accept as prices. */
@AutoConfigureMockMvc
class StrategyLabServiceTest extends IntegrationTestBase {

    private static final Set<Family> QUICK = EnumSet.of(Family.MOMENTUM);

    @Autowired private StrategyLabService lab;
    @Autowired private DailyBarRepository bars;
    @Autowired private MockMvc mvc;

    private static List<LabRequest.Close> weekdays(int days, long seed) {
        Random random = new Random(seed);
        List<LabRequest.Close> rows = new ArrayList<>();
        LocalDate date = LocalDate.of(2021, 1, 4);
        double price = 100;
        while (rows.size() < days) {
            if (date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY) {
                rows.add(new LabRequest.Close(date, BigDecimal.valueOf(price)));
                price *= 1 + 0.01 * random.nextGaussian();
            }
            date = date.plusDays(1);
        }
        return rows;
    }

    private static LabRequest upload(List<LabRequest.Close> rows, Integer searches) {
        return new LabRequest(null, rows, null, QUICK, null, searches);
    }

    @Test
    void aFileOfPricesIsSearchedAtMeridiansOwnCommissionUnlessToldOtherwise() {
        List<LabRequest.Close> rows = weekdays(800, 1);
        LabResponse answer = lab.search(upload(rows, null));

        assertThat(answer.verdict()).isIn(Verdict.LUCK, Verdict.PATTERN);
        assertThat(answer.costBps()).isEqualByComparingTo("25");
        assertThat(answer.tries()).isEqualTo(8);
        assertThat(answer.days()).isEqualTo(800 - 1 - 200);
        assertThat(answer.from()).isEqualTo(rows.get(200).date());
        assertThat(answer.to()).isEqualTo(rows.getLast().date());
        assertThat(answer.warnings().jumps()).isEmpty();
        assertThat(answer.warnings().gaps()).isZero();
        assertThat(answer.luck().curve()).hasSize(8);
        assertThat(answer.holdOut().curve()).hasSizeLessThan(250)
                .anyMatch(point -> point.day() == answer.holdOut().splitDay())
                .last().satisfies(point -> assertThat(point.date()).isEqualTo(answer.to()));
    }

    @Test
    void searchingTheSamePricesAgainRaisesTheBarInsteadOfRollingTheDiceAgain() {
        List<LabRequest.Close> rows = weekdays(800, 2);
        LabResponse once = lab.search(upload(rows, 1));
        LabResponse fourth = lab.search(upload(rows, 4));

        assertThat(fourth.luck().pValue()).isEqualByComparingTo(once.luck().pValue());
        assertThat(once.luck().bar()).isEqualByComparingTo("0.05");
        assertThat(fourth.luck().bar()).isEqualByComparingTo("0.0125");
    }

    @Test
    void recordedDaysAreUsedButNotTheOneStillBeingTraded() {
        Ticker ticker = newTicker("100");
        LocalDate today = LocalDate.now(MarketCalendar.NEW_YORK);
        for (int back = 3; back >= 0; back--) {
            bars.save(new DailyBar(ticker, today.minusDays(back), new BigDecimal("101"), new BigDecimal("99"),
                    new BigDecimal("100"), null, Instant.now()));
        }
        LabResponse answer = lab.search(new LabRequest(ticker.getSymbol(), null, null, QUICK, null, null));

        assertThat(answer.verdict()).isEqualTo(Verdict.NOT_ENOUGH);
        assertThat(answer.to()).isEqualTo(today.minusDays(1));
        assertThat(answer.days()).isZero();
        assertThat(answer.daysNeeded()).isEqualTo(480);
        assertThat(answer.best()).isNull();
        assertThat(answer.luck()).isNull();
    }

    @Test
    void aMadeUpMarketIsTheSameOneEachTimeItsNumberIsAskedFor() {
        LabRequest request = new LabRequest(null, null, 42, QUICK, BigDecimal.ZERO, null);

        assertThat(lab.search(request)).isEqualTo(lab.search(request));
        assertThat(lab.search(request).from()).isNull();
    }

    @Test
    void anUnadjustedSplitAndAMissingMonthArePointedOut() {
        List<LabRequest.Close> rows = weekdays(800, 3);
        for (int i = 500; i < rows.size(); i++) { // two for one
            rows.set(i, new LabRequest.Close(rows.get(i).date(), rows.get(i).close().divide(BigDecimal.TWO)));
        }
        LocalDate splitDay = rows.get(500).date();
        rows.subList(300, 320).clear();
        LabResponse answer = lab.search(upload(rows, null));

        assertThat(answer.warnings().gaps()).isEqualTo(1);
        assertThat(answer.warnings().jumps()).singleElement().satisfies(jump -> {
            assertThat(jump.date()).isEqualTo(splitDay);
            assertThat(jump.changePercent()).isBetween(new BigDecimal("-55"), new BigDecimal("-45"));
        });
    }

    @Test
    void pricesThatCannotBePricesAreRefused() {
        List<LabRequest.Close> backwards = weekdays(700, 4).reversed();
        assertThatThrownBy(() -> lab.search(upload(backwards, null)))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("oldest first");

        List<LabRequest.Close> free = weekdays(700, 4);
        free.set(9, new LabRequest.Close(free.get(9).date(), BigDecimal.ZERO));
        assertThatThrownBy(() -> lab.search(upload(free, null))).isInstanceOf(InvalidRequestException.class);

        List<LabRequest.Close> slipped = weekdays(700, 4);
        slipped.set(9, new LabRequest.Close(slipped.get(9).date(), new BigDecimal("100000")));
        assertThatThrownBy(() -> lab.search(upload(slipped, null)))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("Check that row");
    }

    @Test
    void aSearchNeedsOneSourceSomethingToTryAndACostThatMakesSense() {
        assertThatThrownBy(() -> lab.search(new LabRequest(null, null, null, QUICK, null, null)))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> lab.search(new LabRequest("SPY", null, 1, QUICK, null, null)))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> lab.search(new LabRequest(null, null, 1, Set.of(), null, null)))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> lab.search(new LabRequest(null, null, 1, QUICK, new BigDecimal("-1"), null)))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> lab.search(new LabRequest("NOSUCH", null, null, QUICK, null, null)))
                .isInstanceOf(TickerNotFoundException.class);
    }

    @Test
    void theLabIsOnlyForPeopleWhoAreSignedIn() throws Exception {
        mvc.perform(post("/api/lab/search").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Requested-With", "meridian").content("{\"seed\":1,\"families\":[\"MOMENTUM\"]}"))
                .andExpect(status().isUnauthorized());
    }
}
