package edu.campus.lab.booking;

import static edu.campus.lab.booking.BookingModels.*;
import static edu.campus.lab.booking.BookingRules.ZONE;

import jakarta.validation.Valid;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class BookingApi {
    private final BookingService service;

    public BookingApi(BookingService service) {
        this.service = service;
    }

    @GetMapping("/equipment")
    List<Equipment> equipment() {
        return service.equipment();
    }

    @GetMapping("/equipment/{equipmentId}/availability")
    Availability availability(
            @PathVariable long equipmentId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        checkDate(date);
        var equipment = service.equipment(equipmentId);
        return new Availability(
                equipment,
                date,
                ZONE.getId(),
                service.hours(date),
                BookingRules.GRID_MINUTES,
                BookingRules.limitMinutes(equipment),
                service.blocks(equipmentId, date));
    }

    @PostMapping("/bookings")
    ResponseEntity<Receipt> create(
            @RequestHeader("X-Borrower-Id") long borrowerId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody CreateRequest request) {
        var result = service.create(borrowerId, key, request);
        var location = URI.create("/api/bookings/" + result.receipt().reference());
        if (result.replay()) {
            return ResponseEntity.ok()
                    .location(location)
                    .header("Idempotency-Replayed", "true")
                    .body(result.receipt());
        }
        return ResponseEntity.created(location).body(result.receipt());
    }

    @GetMapping("/bookings/{reference}")
    Booking view(@RequestHeader("X-Borrower-Id") long borrowerId, @PathVariable UUID reference) {
        return service.view(borrowerId, reference);
    }

    @DeleteMapping("/bookings/{reference}")
    Booking cancel(@RequestHeader("X-Borrower-Id") long borrowerId, @PathVariable UUID reference) {
        return service.cancel(borrowerId, reference);
    }

    @GetMapping("/bookings/{reference}/history")
    History history(@RequestHeader("X-Borrower-Id") long borrowerId, @PathVariable UUID reference) {
        return service.history(borrowerId, reference);
    }

    public static void checkDate(LocalDate date) {
        if (date.getYear() < 1 || date.getYear() > 9999) {
            throw LabProblem.invalid("Choose a date from year 0001 through 9999.");
        }
    }

    record Availability(
            Equipment equipment,
            LocalDate date,
            String timeZone,
            Hours openingHours,
            int gridMinutes,
            int maxMinutes,
            List<Block> blocked) {}
}
