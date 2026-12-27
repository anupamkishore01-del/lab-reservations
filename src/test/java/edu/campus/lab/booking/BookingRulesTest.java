package edu.campus.lab.booking;

import static edu.campus.lab.booking.BookingModels.*;
import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

class BookingRulesTest {
    private static final Instant NOW = Instant.parse("2030-04-08T03:00:00Z");
    private static final Hours HOURS = new Hours(LocalTime.of(9, 0), LocalTime.of(17, 0));

    @Test
    void acceptsOpeningClosingAndEquivalentOffsets() {
        BookingRules.validate(slot("2030-04-08T09:00+05:30", "2030-04-08T05:30Z"), HOURS, NOW);
        BookingRules.validate(slot("2030-04-08T15:00+05:30", "2030-04-08T17:00+05:30"), HOURS, NOW);
    }

    @Test
    void rejectsCrossMidnightInKolkataEvenOnSameUtcDate() {
        assertThatThrownBy(
                        () ->
                                BookingRules.validate(
                                        slot("2030-04-08T18:15Z", "2030-04-08T18:45Z"), HOURS, NOW))
                .isInstanceOf(LabProblem.class)
                .hasMessageContaining("same lab day");
    }

    @Test
    void rejectsOffGridIncludingSecondsAndFractions() {
        for (String start :
                new String[] {
                    "2030-04-08T09:01+05:30",
                    "2030-04-08T09:00:01+05:30",
                    "2030-04-08T09:00:00.000000001+05:30"
                }) {
            assertThatThrownBy(
                            () ->
                                    BookingRules.validate(
                                            slot(start, "2030-04-08T09:30+05:30"), HOURS, NOW))
                    .isInstanceOf(LabProblem.class)
                    .hasMessageContaining("15-minute grid");
        }
    }

    @Test
    void rejectsNonpositiveAndOverlongIntervals() {
        for (String end :
                new String[] {
                    "2030-04-08T09:00+05:30", "2030-04-08T08:45+05:30", "2030-04-08T11:15+05:30"
                }) {
            assertThatThrownBy(
                            () ->
                                    BookingRules.validate(
                                            slot("2030-04-08T09:00+05:30", end), HOURS, NOW))
                    .isInstanceOf(LabProblem.class)
                    .hasMessageContaining("2 hours");
        }
    }

    @Test
    void rejectsPastAndOutsideHours() {
        var time = slot("2030-04-08T08:00+05:30", "2030-04-08T08:15+05:30");
        assertThatThrownBy(() -> BookingRules.validate(time, HOURS, NOW))
                .hasMessageContaining("passed");
        var evening = slot("2030-04-08T17:00+05:30", "2030-04-08T17:15+05:30");
        assertThatThrownBy(() -> BookingRules.validate(evening, HOURS, NOW))
                .hasMessageContaining("opening hours");
        assertThatThrownBy(() -> BookingRules.validate(evening, null, NOW))
                .hasMessageContaining("opening hours");
    }

    @Test
    void osc02HasATighterLimit() {
        var scope = new Equipment(4, "OSC-02", "Oscilloscope 02", "OSCILLOSCOPE", "Bench B2");
        BookingRules.validateEquipment(
                scope, slot("2030-04-08T09:00+05:30", "2030-04-08T10:00+05:30"));
        assertThatThrownBy(
                        () ->
                                BookingRules.validateEquipment(
                                        scope,
                                        slot("2030-04-08T09:00+05:30", "2030-04-08T10:15+05:30")))
                .isInstanceOf(LabProblem.class)
                .hasMessageContaining("OSC-02");
    }

    private static Slot slot(String start, String end) {
        return new Slot(
                OffsetDateTime.parse(start).toInstant(), OffsetDateTime.parse(end).toInstant());
    }
}
