package edu.campus.lab.booking;

import static edu.campus.lab.booking.BookingModels.*;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

public final class BookingRules {
    public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    public static final int GRID_MINUTES = 15;
    public static final int MAX_MINUTES = 120;

    private BookingRules() {}

    public static void validate(Slot slot, Hours hours, Instant now) {
        var start = slot.startsAt().atZone(ZONE);
        var end = slot.endsAt().atZone(ZONE);
        if (!start.toLocalDate().equals(end.toLocalDate())) {
            throw LabProblem.invalid("A booking must start and end on the same lab day.");
        }
        if (!aligned(slot.startsAt()) || !aligned(slot.endsAt())) {
            throw LabProblem.invalid("Start and end must fall on the 15-minute grid.");
        }
        var duration = Duration.between(start, end);
        if (duration.isNegative() || duration.isZero() || duration.toMinutes() > MAX_MINUTES) {
            throw LabProblem.invalid("A booking must last between 15 minutes and 2 hours.");
        }
        if (slot.startsAt().isBefore(now)) {
            throw LabProblem.invalid("Choose a start time that has not passed.");
        }
        if (hours == null
                || start.toLocalTime().isBefore(hours.opens())
                || end.toLocalTime().isAfter(hours.closes())) {
            throw LabProblem.invalid("The requested slot is outside lab opening hours.");
        }
    }

    public static void validateEquipment(Equipment equipment, Slot slot) {
        int limit = limitMinutes(equipment);
        if (Duration.between(slot.startsAt(), slot.endsAt()).toMinutes() > limit) {
            throw LabProblem.invalid(
                    "%s can be reserved for up to %d minutes per booking."
                            .formatted(equipment.assetTag(), limit));
        }
    }

    public static int limitMinutes(Equipment equipment) {
        return "OSC-02".equals(equipment.assetTag()) ? 60 : MAX_MINUTES;
    }

    private static boolean aligned(Instant instant) {
        return instant.getNano() == 0 && instant.getEpochSecond() % (GRID_MINUTES * 60) == 0;
    }
}
