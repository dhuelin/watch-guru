package com.dhuelin.dev.watchguru.mail;

/** Sends a plain-text mail. One small seam, so the provider can change (#213). */
public interface Mailer {

    /** @throws MailException when the provider refused or could not be reached */
    void send(String to, String subject, String text);

    /**
     * Whether a mail handed over is going anywhere. When it is not, whatever
     * depends on a mail arriving is switched off rather than left half working.
     */
    default boolean available() {
        return true;
    }

    class MailException extends RuntimeException {
        public MailException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
