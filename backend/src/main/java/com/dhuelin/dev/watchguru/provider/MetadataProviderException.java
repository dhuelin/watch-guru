package com.dhuelin.dev.watchguru.provider;

/** Raised when the upstream metadata source fails or is not usable. */
public class MetadataProviderException extends RuntimeException {

    private final boolean temporary;

    public MetadataProviderException(String message) {
        this(message, null, false);
    }

    public MetadataProviderException(String message, Throwable cause) {
        this(message, cause, false);
    }

    /**
     * @param temporary whether asking again later may go differently; see
     *                  {@link #isTemporary()}
     */
    public MetadataProviderException(String message, Throwable cause, boolean temporary) {
        super(message, cause);
        this.temporary = temporary;
    }

    /**
     * Whether the provider could not be reached, as opposed to having given
     * an answer: no connection, a time-out, a 429, a server error, or a call
     * not made because the circuit is open.
     *
     * <p>False for a real answer (a 404, a refused token, an empty body):
     * asking again gets the same. A caller that reads a history in order
     * waits at a temporary failure and passes over the other kind.
     */
    public boolean isTemporary() {
        return temporary;
    }
}
