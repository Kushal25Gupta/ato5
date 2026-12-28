package app.fivemore.service;

import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Shared HTTP error envelope for all v1 endpoints. */
@RestControllerAdvice(
    assignableTypes = {
      SimulationApi.class,
      LocationApi.class,
      ButterflyApi.class,
      AskApi.class,
      DailyApi.class,
      TransitousApi.class
    })
final class ApiErrors {
  record Problem(String reason, String message, String requestId) {}

  static final class Failure extends RuntimeException {
    final int status;
    final String reason;

    Failure(int status, String reason, String message) {
      super(message);
      this.status = status;
      this.reason = reason;
    }

    static Failure invalid(String message) {
      return new Failure(422, "INVALID_SCENARIO", message);
    }
  }

  @ExceptionHandler(Failure.class)
  ResponseEntity<Problem> failure(Failure e) {
    return ResponseEntity.status(e.status)
        .body(new Problem(e.reason, e.getMessage(), UUID.randomUUID().toString()));
  }

  @ExceptionHandler({
    HttpMessageNotReadableException.class,
    MissingServletRequestParameterException.class
  })
  ResponseEntity<Problem> malformed() {
    return failure(
        new Failure(400, "MALFORMED", "Check the fields and data types in the request."));
  }
}
