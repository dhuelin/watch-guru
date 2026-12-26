package com.dhuelin.dev.watchguru.mail;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Sending mail (#213): sign-up and password-reset codes.
 *
 * @param resendApiKey the Resend API key ({@code WATCH_GURU_MAIL_RESEND_API_KEY});
 *                     blank means no mail leaves the server and each one is
 *                     only logged, without its code
 * @param from         the sender, on a domain verified at Resend
 * @param logCodes     local development only: log the code itself, so sign-up
 *                     can be tried without a mail account
 * @param codesPerHour a ceiling on sign-in mails to all addresses together
 *                     in one hour; past it nothing is mailed until it turns
 * @param codesPerDay  the same for one day (UTC)
 */
@ConfigurationProperties(prefix = "watch-guru.mail")
public record MailProperties(
        @DefaultValue("") String resendApiKey,
        @DefaultValue("Watch Guru <no-reply@moonwiselabs.com>") String from,
        @DefaultValue("false") boolean logCodes,
        @DefaultValue("100") int codesPerHour,
        @DefaultValue("500") int codesPerDay) {

    public boolean configured() {
        return resendApiKey != null && !resendApiKey.isBlank();
    }
}
