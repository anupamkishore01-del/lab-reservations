package edu.campus.lab.booking;

import static edu.campus.lab.booking.BookingModels.*;
import static edu.campus.lab.booking.BookingRules.ZONE;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BookingService {
    private final JdbcClient db;
    private final Clock clock;
    private final TransactionTemplate transaction;

    public BookingService(JdbcClient db, Clock clock, PlatformTransactionManager manager) {
        this.db = db;
        this.clock = clock;
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public List<Equipment> equipment() {
        return db.sql("SELECT id, asset_tag, name, category, bench FROM equipment ORDER BY id")
                .query(Equipment.class)
                .list();
    }

    public List<Borrower> borrowers() {
        return db.sql("SELECT id, display_name AS name FROM borrower ORDER BY id")
                .query(Borrower.class)
                .list();
    }

    public Hours hours(LocalDate day) {
        return db.sql("SELECT opens, closes FROM opening_hours WHERE weekday = ?")
                .param(day.getDayOfWeek().getValue())
                .query(
                        (row, index) ->
                                new Hours(
                                        row.getObject("opens", LocalTime.class),
                                        row.getObject("closes", LocalTime.class)))
                .optional()
                .orElse(null);
    }

    public Equipment equipment(long equipmentId) {
        return db.sql("SELECT id, asset_tag, name, category, bench FROM equipment WHERE id = ?")
                .param(equipmentId)
                .query(Equipment.class)
                .optional()
                .orElseThrow(
                        () ->
                                LabProblem.missing(
                                        "equipment-not-found", "No equipment has that ID."));
    }

    public List<Block> blocks(long equipmentId, LocalDate day) {
        return db.sql(
                        """
                SELECT kind, starts_at, ends_at, reason FROM lab_slot
                WHERE equipment_id = ? AND cancelled_at IS NULL AND starts_at < ? AND ends_at > ?
                ORDER BY starts_at, id
                """)
                .params(
                        equipmentId,
                        day.plusDays(1).atStartOfDay(ZONE).toOffsetDateTime(),
                        day.atStartOfDay(ZONE).toOffsetDateTime())
                .query(
                        (row, index) ->
                                new Block(
                                        row.getString("kind"),
                                        instant(row, "starts_at"),
                                        instant(row, "ends_at"),
                                        row.getString("reason")))
                .list();
    }

    public Creation create(long borrowerId, String key, CreateRequest request) {
        if (key != null && !key.matches("[!-~]{1,100}")) {
            throw LabProblem.invalid(
                    "Idempotency-Key must contain 1–100 printable ASCII characters without spaces.");
        }
        for (int attempt = 1; ; attempt++) {
            try {
                return transaction.execute(status -> reserve(borrowerId, key, request));
            } catch (DataAccessException failure) {
                PSQLException postgres = postgresCause(failure);
                if (postgres != null
                        && "23P01".equals(postgres.getSQLState())
                        && postgres.getServerErrorMessage() != null
                        && "no_active_equipment_overlap"
                                .equals(postgres.getServerErrorMessage().getConstraint())) {
                    throw LabProblem.collision();
                }
                // An exclusion check can deadlock when two uncommitted inserts see each other.
                if (postgres == null || !"40P01".equals(postgres.getSQLState()) || attempt == 3) {
                    throw failure;
                }
            }
        }
    }

    private Creation reserve(long borrowerId, String key, CreateRequest request) {
        requireBorrower(borrowerId);
        var slot = new Slot(request.startsAt().toInstant(), request.endsAt().toInstant());
        UUID reference = UUID.randomUUID();
        if (key != null) {
            var prior = replay(borrowerId, key, request.equipmentId(), slot);
            if (prior != null) {
                return prior;
            }
        }
        var gear = equipment(request.equipmentId());
        if (key != null) {
            int claimed =
                    db.sql(
                                    """
                    INSERT INTO booking_request (borrower_id, request_key, equipment_id, starts_at, ends_at, booking_id)
                    VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (borrower_id, request_key) DO NOTHING
                    """)
                            .params(
                                    borrowerId,
                                    key,
                                    gear.id(),
                                    utc(slot.startsAt()),
                                    utc(slot.endsAt()),
                                    reference)
                            .update();
            if (claimed == 0) {
                // The unique index waited for the winner. A new READ COMMITTED statement sees its
                // result.
                return replay(borrowerId, key, gear.id(), slot);
            }
        }
        BookingRules.validate(
                slot, hours(slot.startsAt().atZone(ZONE).toLocalDate()), clock.instant());
        BookingRules.validateEquipment(gear, slot);
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        db.sql(
                        """
                INSERT INTO lab_slot (id, equipment_id, borrower_id, kind, starts_at, ends_at, created_at)
                VALUES (?, ?, ?, 'BOOKING', ?, ?, ?)
                """)
                .params(
                        reference,
                        gear.id(),
                        borrowerId,
                        utc(slot.startsAt()),
                        utc(slot.endsAt()),
                        utc(now))
                .update();
        recordEvent(reference, "CREATED", now);
        return new Creation(
                new Receipt(reference, borrowerId, gear.id(), slot.startsAt(), slot.endsAt(), now),
                false);
    }

    private Creation replay(long borrowerId, String key, long equipmentId, Slot slot) {
        return db.sql(
                        """
                SELECT booking_id, equipment_id, starts_at, ends_at FROM booking_request
                WHERE borrower_id = ? AND request_key = ?
                """)
                .params(borrowerId, key)
                .query(
                        (row, index) -> {
                            if (row.getLong("equipment_id") != equipmentId
                                    || !instant(row, "starts_at").equals(slot.startsAt())
                                    || !instant(row, "ends_at").equals(slot.endsAt())) {
                                throw LabProblem.changedKey();
                            }
                            return row.getObject("booking_id", UUID.class);
                        })
                .optional()
                .map(reference -> new Creation(view(borrowerId, reference).receipt(), true))
                .orElse(null);
    }

    public Booking view(long borrowerId, UUID reference) {
        return find(borrowerId, reference, false);
    }

    @Transactional
    public History history(long borrowerId, UUID reference) {
        var booking =
                db.sql(
                                """
                SELECT * FROM lab_slot WHERE id = ? AND borrower_id = ? AND kind = 'BOOKING' FOR SHARE
                """)
                        .params(reference, borrowerId)
                        .query(BookingService::booking)
                        .optional()
                        .orElseThrow(BookingService::missingBooking);
        var events =
                db.sql(
                                """
                SELECT id, event_type, occurred_at FROM booking_event WHERE booking_id = ? ORDER BY id
                """)
                        .param(reference)
                        .query(
                                (row, index) ->
                                        new Event(
                                                row.getLong("id"),
                                                row.getString("event_type"),
                                                instant(row, "occurred_at")))
                        .list();
        return new History(booking, events);
    }

    public List<Booking> dailyBookings(long borrowerId, LocalDate day) {
        return db.sql(
                        """
                SELECT * FROM lab_slot WHERE borrower_id = ? AND kind = 'BOOKING'
                AND starts_at >= ? AND starts_at < ? ORDER BY starts_at, id
                """)
                .params(
                        borrowerId,
                        day.atStartOfDay(ZONE).toOffsetDateTime(),
                        day.plusDays(1).atStartOfDay(ZONE).toOffsetDateTime())
                .query(BookingService::booking)
                .list();
    }

    @Transactional
    public Booking cancel(long borrowerId, UUID reference) {
        var current = find(borrowerId, reference, true);
        if (current.cancelledAt() != null) {
            return current;
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (now.isBefore(current.receipt().createdAt())) {
            now = current.receipt().createdAt();
        }
        db.sql("UPDATE lab_slot SET cancelled_at = ? WHERE id = ?")
                .params(utc(now), reference)
                .update();
        recordEvent(reference, "CANCELLED", now);
        return new Booking(current.receipt(), "CANCELLED", now);
    }

    private Booking find(long borrowerId, UUID reference, boolean lock) {
        return db.sql(
                        "SELECT * FROM lab_slot WHERE id = ? AND borrower_id = ? AND kind = 'BOOKING'"
                                + (lock ? " FOR UPDATE" : ""))
                .params(reference, borrowerId)
                .query(BookingService::booking)
                .optional()
                .orElseThrow(BookingService::missingBooking);
    }

    private static LabProblem missingBooking() {
        return LabProblem.missing(
                "booking-not-found", "No booking has that reference for this borrower.");
    }

    private void requireBorrower(long borrowerId) {
        if (!db.sql("SELECT EXISTS (SELECT 1 FROM borrower WHERE id = ?)")
                .param(borrowerId)
                .query(Boolean.class)
                .single()) {
            throw LabProblem.missing("borrower-not-found", "No demo borrower has that ID.");
        }
    }

    private void recordEvent(UUID reference, String type, Instant now) {
        db.sql("INSERT INTO booking_event (booking_id, event_type, occurred_at) VALUES (?, ?, ?)")
                .params(reference, type, utc(now))
                .update();
    }

    private static Booking booking(ResultSet row, int index) throws SQLException {
        var receipt =
                new Receipt(
                        row.getObject("id", UUID.class),
                        row.getLong("borrower_id"),
                        row.getLong("equipment_id"),
                        instant(row, "starts_at"),
                        instant(row, "ends_at"),
                        instant(row, "created_at"));
        Instant cancelled = instant(row, "cancelled_at");
        return new Booking(receipt, cancelled == null ? "ACTIVE" : "CANCELLED", cancelled);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static PSQLException postgresCause(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof PSQLException sql) {
                return sql;
            }
        }
        return null;
    }
}
