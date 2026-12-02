package ru.nsu.newspaper.server;

import ru.nsu.newspaper.protocol.Protocol.FailureCode;

final class ApiException extends RuntimeException {
    final int status;
    final FailureCode code;
    ApiException(int status, String message) { this(status, message, null); }
    ApiException(int status, String message, FailureCode code) {
        super(message);
        this.status = status;
        this.code = code;
    }
}
