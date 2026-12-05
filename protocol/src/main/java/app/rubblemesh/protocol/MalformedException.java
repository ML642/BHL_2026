package app.rubblemesh.protocol;

/** Thrown by decoders for truncated, oversized or otherwise invalid bytes. Receivers drop the input. */
public final class MalformedException extends RuntimeException {
    public MalformedException(String message) {
        super(message);
    }
}
