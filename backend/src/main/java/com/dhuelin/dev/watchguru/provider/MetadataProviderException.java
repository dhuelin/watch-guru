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
     * Whether the provider said nothing about what was asked for: no
     * connection, a time-out, an answer that broke off or could not be read,
     * a 429, a server error, this deployment's token refused (401, 403), or
     * a call not made because the circuit is open.
     *
     * <p>False for an answer about it (a 404, a 400, an empty body), and for
     * a deployment set up without a provider: asking again gets the same. A
     * caller that reads a history in order waits at a temporary failure and
     * passes over the other kind.
     */
    public boolean isTemporary() {
        return temporary;
    }
}
