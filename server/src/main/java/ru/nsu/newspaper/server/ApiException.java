package ru.nsu.newspaper.server;

import ru.nsu.newspaper.protocol.Protocol.FailureCode;

public final class ApiException extends RuntimeException {
    private final int status;
    private final FailureCode code;

    public ApiException(int status, String message) { this(status, message, null); }

    ApiException(int status, String message, FailureCode code) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() { return status; }
    public FailureCode code() { return code; }
}
