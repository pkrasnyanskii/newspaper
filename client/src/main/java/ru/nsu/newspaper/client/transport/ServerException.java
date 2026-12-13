package ru.nsu.newspaper.client.transport;

import java.io.IOException;
import ru.nsu.newspaper.protocol.Protocol.FailureCode;

public final class ServerException extends IOException {
    private final int status;
    private final FailureCode code;
    public ServerException(int status, String message, FailureCode code) {
        super(message);
        this.status = status;
        this.code = code;
    }
    public int status() { return status; }
    public FailureCode code() { return code; }
}
