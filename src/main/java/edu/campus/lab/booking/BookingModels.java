package edu.campus.lab.booking;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class BookingModels {
    private BookingModels() {}

    public record Equipment(long id, String assetTag, String name, String category, String bench) {}

    public record Borrower(long id, String name) {}

    public record Hours(LocalTime opens, LocalTime closes) {}

    public record CreateRequest(
            @NotNull @Positive Long equipmentId,
            @NotNull OffsetDateTime startsAt,
            @NotNull OffsetDateTime endsAt) {}

    public record Slot(Instant startsAt, Instant endsAt) {}

    public record Block(String kind, Instant startsAt, Instant endsAt, String reason) {}

    public record Receipt(
            UUID reference,
            long borrowerId,
            long equipmentId,
            Instant startsAt,
            Instant endsAt,
            Instant createdAt) {}

    public record Booking(Receipt receipt, String status, Instant cancelledAt) {}

    public record Event(long sequence, String type, Instant occurredAt) {}

    public record History(Booking booking, List<Event> events) {}

    public record Creation(Receipt receipt, boolean replay) {}
}
