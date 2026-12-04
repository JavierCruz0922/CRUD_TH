package edu.recursoshumanos.server;

final class DomainException extends RuntimeException {
    private final String code;

    DomainException(String code, String message) {
        super(message);
        this.code = code;
    }

    String code() {
        return code;
    }
}
