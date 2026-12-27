package edu.campus.lab.booking;

import org.springframework.http.HttpStatus;

public final class LabProblem extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public LabProblem(HttpStatus status, String code, String detail) {
        super(detail);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static LabProblem invalid(String detail) {
        return new LabProblem(HttpStatus.BAD_REQUEST, "invalid-request", detail);
    }

    public static LabProblem missing(String code, String detail) {
        return new LabProblem(HttpStatus.NOT_FOUND, code, detail);
    }

    public static LabProblem collision() {
        return new LabProblem(
                HttpStatus.CONFLICT,
                "slot-conflict",
                "That equipment is already booked or out of service during part of the requested time. Choose another slot.");
    }

    public static LabProblem changedKey() {
        return new LabProblem(
                HttpStatus.CONFLICT,
                "idempotency-conflict",
                "This Idempotency-Key already belongs to a different request for this borrower.");
    }
}
