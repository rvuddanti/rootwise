package dev.rootwise.incident.domain;

/** A business rule was violated (maps to HTTP 409). */
public class DomainException extends RuntimeException {
    public DomainException(String message) {
        super(message);
    }
}
