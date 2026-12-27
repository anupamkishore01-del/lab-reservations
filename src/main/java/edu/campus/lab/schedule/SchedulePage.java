package edu.campus.lab.schedule;

import static edu.campus.lab.booking.BookingModels.*;
import static edu.campus.lab.booking.BookingRules.ZONE;

import edu.campus.lab.booking.BookingApi;
import edu.campus.lab.booking.BookingRules;
import edu.campus.lab.booking.BookingService;
import edu.campus.lab.booking.LabProblem;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class SchedulePage {
    private static final DateTimeFormatter DAY_LABEL =
            DateTimeFormatter.ofPattern("EEEE, MMMM d, uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter TIME_LABEL =
            DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
    private final BookingService service;
    private final Clock clock;

    public SchedulePage(BookingService service, Clock clock) {
        this.service = service;
        this.clock = clock;
    }

    @GetMapping("/")
    String daily(
            @RequestParam(required = false) String date,
            @RequestParam(defaultValue = "1") long borrower,
            @RequestParam(required = false) UUID confirmation,
            Model model,
            HttpServletResponse response) {
        LocalDate day;
        try {
            day = date == null ? LocalDate.now(clock.withZone(ZONE)) : parseDate(date);
        } catch (LabProblem problem) {
            response.setStatus(problem.status().value());
            model.addAttribute("formError", problem.getMessage());
            day = LocalDate.now(clock.withZone(ZONE));
        }
        if (confirmation != null) {
            try {
                model.addAttribute(
                        "confirmation", service.view(borrower, confirmation).receipt().reference());
            } catch (LabProblem problem) {
                response.setStatus(problem.status().value());
                model.addAttribute("formError", problem.getMessage());
            }
        }
        return render(day, borrower, null, null, null, UUID.randomUUID().toString(), model);
    }

    @PostMapping("/schedule/bookings")
    String book(
            @RequestParam String date,
            @RequestParam long borrower,
            @RequestParam long equipmentId,
            @RequestParam String start,
            @RequestParam String end,
            @RequestParam String key,
            RedirectAttributes redirect,
            Model model,
            HttpServletResponse response) {
        LocalDate day = LocalDate.now(clock.withZone(ZONE));
        try {
            day = parseDate(date);
            var request =
                    new CreateRequest(
                            equipmentId,
                            day.atTime(parseTime(start)).atZone(ZONE).toOffsetDateTime(),
                            day.atTime(parseTime(end)).atZone(ZONE).toOffsetDateTime());
            var result = service.create(borrower, key, request);
            redirect.addAttribute("date", day.toString())
                    .addAttribute("borrower", borrower)
                    .addAttribute("confirmation", result.receipt().reference());
            return "redirect:/#reservations";
        } catch (LabProblem problem) {
            response.setStatus(problem.status().value());
            model.addAttribute("formError", problem.getMessage());
            return render(
                    day, borrower, equipmentId, start, end, UUID.randomUUID().toString(), model);
        }
    }

    @PostMapping("/schedule/cancel")
    String cancel(
            @RequestParam UUID reference,
            @RequestParam long borrower,
            @RequestParam String date,
            RedirectAttributes redirect,
            Model model,
            HttpServletResponse response) {
        LocalDate day = LocalDate.now(clock.withZone(ZONE));
        try {
            day = parseDate(date);
            service.cancel(borrower, reference);
            redirect.addAttribute("date", day.toString())
                    .addAttribute("borrower", borrower)
                    .addFlashAttribute("cancelled", true);
            return "redirect:/#reservations";
        } catch (LabProblem problem) {
            response.setStatus(problem.status().value());
            model.addAttribute("formError", problem.getMessage());
            return render(day, borrower, null, null, null, UUID.randomUUID().toString(), model);
        }
    }

    @ExceptionHandler(DataAccessException.class)
    String unavailable(DataAccessException failure, HttpServletResponse response) {
        org.slf4j.LoggerFactory.getLogger(SchedulePage.class)
                .error("Schedule database operation failed", failure);
        response.setStatus(503);
        return "unavailable";
    }

    private String render(
            LocalDate day,
            long borrower,
            Long equipmentId,
            String start,
            String end,
            String key,
            Model model) {
        var borrowers = service.borrowers();
        long selectedBorrower =
                borrowers.stream().anyMatch(person -> person.id() == borrower)
                        ? borrower
                        : borrowers.stream().findFirst().map(Borrower::id).orElse(0L);
        var hours = service.hours(day);
        var gear = service.equipment();
        model.addAttribute("day", day)
                .addAttribute("dayLabel", day.format(DAY_LABEL))
                .addAttribute("today", LocalDate.now(clock.withZone(ZONE)))
                .addAttribute("hours", hours)
                .addAttribute("borrowers", borrowers)
                .addAttribute("selectedBorrower", selectedBorrower)
                .addAttribute("gear", gear)
                .addAttribute(
                        "equipmentLimits",
                        gear.stream()
                                .filter(
                                        item ->
                                                BookingRules.limitMinutes(item)
                                                        < BookingRules.MAX_MINUTES)
                                .map(
                                        item ->
                                                item.assetTag()
                                                        + " · "
                                                        + BookingRules.limitMinutes(item)
                                                        + " min")
                                .toList())
                .addAttribute("equipmentId", equipmentId)
                .addAttribute("key", key)
                .addAttribute(
                        "start",
                        start == null && hours != null ? hours.opens().format(TIME_LABEL) : start)
                .addAttribute(
                        "end",
                        end == null && hours != null
                                ? hours.opens().plusMinutes(15).format(TIME_LABEL)
                                : end);
        if (hours != null) {
            model.addAttribute(
                    "rows",
                    gear.stream()
                            .map(
                                    item ->
                                            new ScheduleRow(
                                                    item,
                                                    service.blocks(item.id(), day).stream()
                                                            .map(
                                                                    block ->
                                                                            segment(
                                                                                    block, hours,
                                                                                    day))
                                                            .filter(value -> value != null)
                                                            .toList()))
                            .toList());
            model.addAttribute(
                    "ticks",
                    java.util.stream.IntStream.rangeClosed(0, 4)
                            .mapToObj(
                                    index ->
                                            hours.opens()
                                                    .plusMinutes(
                                                            Duration.between(
                                                                                    hours.opens(),
                                                                                    hours.closes())
                                                                            .toMinutes()
                                                                    * index
                                                                    / 4)
                                                    .format(TIME_LABEL))
                            .toList());
        }
        model.addAttribute(
                "reservations",
                service.dailyBookings(selectedBorrower, day).stream()
                        .map(
                                booking ->
                                        new ReservationRow(
                                                booking,
                                                gear.stream()
                                                        .filter(
                                                                item ->
                                                                        item.id()
                                                                                == booking.receipt()
                                                                                        .equipmentId())
                                                        .findFirst()
                                                        .orElseThrow(),
                                                booking.receipt()
                                                        .startsAt()
                                                        .atZone(ZONE)
                                                        .format(TIME_LABEL),
                                                booking.receipt()
                                                        .endsAt()
                                                        .atZone(ZONE)
                                                        .format(TIME_LABEL)))
                        .toList());
        return "schedule";
    }

    private Segment segment(Block block, Hours hours, LocalDate day) {
        double minutes = Duration.between(hours.opens(), hours.closes()).toMinutes();
        var opening = day.atTime(hours.opens()).atZone(ZONE);
        var start = block.startsAt().atZone(ZONE);
        var end = block.endsAt().atZone(ZONE);
        double left = Math.max(0, Duration.between(opening, start).toMinutes() / minutes * 100);
        double right = Math.min(100, Duration.between(opening, end).toMinutes() / minutes * 100);
        if (right <= left) {
            return null;
        }
        boolean maintenance = block.kind().equals("MAINTENANCE");
        String label =
                (maintenance ? block.reason() : "Reserved")
                        + " · "
                        + (start.isBefore(opening)
                                ? hours.opens().format(TIME_LABEL)
                                : start.format(TIME_LABEL))
                        + "–"
                        + (end.isAfter(day.atTime(hours.closes()).atZone(ZONE))
                                ? hours.closes().format(TIME_LABEL)
                                : end.format(TIME_LABEL));
        return new Segment(
                maintenance,
                label,
                String.format(Locale.ROOT, "left:%.4f%%;width:%.4f%%", left, right - left));
    }

    private static LocalDate parseDate(String value) {
        try {
            LocalDate day = LocalDate.parse(value);
            BookingApi.checkDate(day);
            return day;
        } catch (DateTimeParseException failure) {
            throw LabProblem.invalid("Choose a valid date.");
        }
    }

    private static LocalTime parseTime(String value) {
        try {
            return LocalTime.parse(value);
        } catch (DateTimeParseException failure) {
            throw LabProblem.invalid("Enter a start and end time in lab local time.");
        }
    }

    public record ScheduleRow(Equipment equipment, java.util.List<Segment> segments) {}

    public record Segment(boolean maintenance, String label, String style) {}

    public record ReservationRow(Booking booking, Equipment equipment, String start, String end) {}
}
