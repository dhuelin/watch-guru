package com.dhuelin.dev.watchguru.mail;

/** Sends a plain-text mail. One small seam, so the provider can change (#213). */
public interface Mailer {

    /** @throws MailException when the provider refused or could not be reached */
    void send(String to, String subject, String text);

    class MailException extends RuntimeException {
        public MailException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
