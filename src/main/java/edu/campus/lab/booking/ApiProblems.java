package edu.campus.lab.booking;

import java.net.URI;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestValueException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = BookingApi.class)
public class ApiProblems {
    @ExceptionHandler(LabProblem.class)
    ProblemDetail domain(LabProblem failure) {
        return problem(failure.status(), failure.code(), failure.getMessage());
    }

    @ExceptionHandler({
        HttpMessageNotReadableException.class,
        MethodArgumentNotValidException.class,
        MissingRequestValueException.class,
        MethodArgumentTypeMismatchException.class
    })
    ProblemDetail invalid(Exception failure) {
        return domain(
                LabProblem.invalid(
                        "Check the borrower header, path, query and JSON fields. Booking times require an explicit UTC offset."));
    }

    @ExceptionHandler(DataAccessException.class)
    ProblemDetail database(DataAccessException failure) {
        org.slf4j.LoggerFactory.getLogger(ApiProblems.class)
                .error("Database operation failed", failure);
        return problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "database-error",
                "The lab database could not complete the request.");
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("urn:campus-lab:problem:" + code));
        problem.setProperty("code", code);
        return problem;
    }
}
