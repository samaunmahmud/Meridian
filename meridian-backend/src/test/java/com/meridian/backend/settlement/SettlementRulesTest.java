package com.meridian.backend.settlement;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SettlementRulesTest {

    // Weekdays, minus the 2024 NYSE closures the dates below run through.
    private static final Set<LocalDate> CLOSED = Set.of(
            LocalDate.of(2024, 5, 27),   // Memorial Day
            LocalDate.of(2024, 3, 29),   // Good Friday
            LocalDate.of(2024, 11, 28)); // Thanksgiving

    private static final Predicate<LocalDate> US_DAYS = day ->
            day.getDayOfWeek() != DayOfWeek.SATURDAY
                    && day.getDayOfWeek() != DayOfWeek.SUNDAY
                    && !CLOSED.contains(day);

    private static final Predicate<LocalDate> WEEKDAYS = day ->
            day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY;

    @Test
    void usEquitiesSettledOnTPlusTwoUntilTheDayTheCycleShortened() {
        // The last trade date on the old cycle, and the first on the new one.
        assertThat(SettlementRules.cycleDays(SettlementVenue.US, LocalDate.of(2024, 5, 24))).isEqualTo(2);
        assertThat(SettlementRules.cycleDays(SettlementVenue.US, SettlementRules.US_T1_FROM)).isEqualTo(1);
        assertThat(SettlementRules.cycleDays(SettlementVenue.US, LocalDate.of(2026, 1, 5))).isEqualTo(1);
    }

    @Test
    void ukAndEuEquitiesStayOnTPlusTwoUntilTheEleventhOfOctoberTwentyTwentySeven() {
        assertThat(SettlementRules.cycleDays(SettlementVenue.UK_EU, LocalDate.of(2027, 10, 8))).isEqualTo(2);
        assertThat(SettlementRules.cycleDays(SettlementVenue.UK_EU, SettlementRules.UK_EU_T1_FROM)).isEqualTo(1);
    }

    @Test
    void cryptoSettlesTheDayItTrades() {
        LocalDate saturday = LocalDate.of(2024, 6, 1);
        assertThat(SettlementRules.cycleDays(SettlementVenue.CRYPTO, saturday)).isZero();
        // T+0 ignores the calendar entirely: a Saturday fill settles on the Saturday.
        assertThat(SettlementRules.settlementDate(SettlementVenue.CRYPTO, saturday, US_DAYS)).isEqualTo(saturday);
    }

    @Test
    void theCycleCountsSettlementDaysSoAWeekendDoesNotCount() {
        // Thursday on T+2 reaches Monday, not Saturday.
        assertThat(SettlementRules.settlementDate(LocalDate.of(2024, 6, 6), 2, US_DAYS))
                .isEqualTo(LocalDate.of(2024, 6, 10));
        // Friday on T+1 reaches Monday.
        assertThat(SettlementRules.settlementDate(LocalDate.of(2024, 6, 7), 1, US_DAYS))
                .isEqualTo(LocalDate.of(2024, 6, 10));
    }

    @Test
    void aHolidayInsideTheCyclePushesSettlementOutADay() {
        // Thursday 23 May 2024 on T+2: Friday counts, Memorial Day does not, so it lands on the Tuesday.
        assertThat(SettlementRules.settlementDate(SettlementVenue.US, LocalDate.of(2024, 5, 23), US_DAYS))
                .isEqualTo(LocalDate.of(2024, 5, 28));
        // The Friday before Good Friday, on T+2: the closure costs it a day too.
        assertThat(SettlementRules.settlementDate(SettlementVenue.US, LocalDate.of(2024, 3, 27), US_DAYS))
                .isEqualTo(LocalDate.of(2024, 4, 1));
    }

    @Test
    void theDayTheUkCycleShortensTwoTradeDatesLandOnTheSameSettlementDay() {
        // The Friday before on T+2 and the Monday itself on T+1 both settle on the Tuesday: the day the
        // market compresses, and the reason the transition needs a weekend.
        LocalDate friday = LocalDate.of(2027, 10, 8);
        LocalDate monday = SettlementRules.UK_EU_T1_FROM;
        assertThat(SettlementRules.settlementDate(SettlementVenue.UK_EU, friday, WEEKDAYS))
                .isEqualTo(LocalDate.of(2027, 10, 12));
        assertThat(SettlementRules.settlementDate(SettlementVenue.UK_EU, monday, WEEKDAYS))
                .isEqualTo(LocalDate.of(2027, 10, 12));
    }

    @Test
    void aTradeDateThatIsItselfAClosedDayStillCountsForwardFromTheNextOpenOne() {
        // Nothing fills on a closed day, but a history can carry one; counting from the next open day is the
        // only reading that does not invent a settlement in the past.
        assertThat(SettlementRules.settlementDate(LocalDate.of(2024, 5, 25), 1, US_DAYS))
                .isEqualTo(LocalDate.of(2024, 5, 28));
    }

    @Test
    void aNegativeCycleIsRejectedRatherThanQuietlyCountingBackwards() {
        assertThatThrownBy(() -> SettlementRules.settlementDate(LocalDate.of(2024, 6, 6), -1, US_DAYS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("negative");
    }
}
