package com.dhuelin.dev.watchguru.notifications.service;

/**
 * What a push says and where tapping it goes.
 *
 * @param title    the series name; the notification's bold line
 * @param body     what happened, in the user's terms
 * @param deepLink {@code watchguru://titles/{id}/episodes/{id}} -- the episode
 *                 to open, ready to mark watched
 * @param imageUrl the episode still, for a rich notification, or null
 * @param series   the same for every message about one series, which is how a
 *                 phone stacks them
 * @param about    the same for every message about one episode, so that one
 *                 sent twice replaces itself instead of buzzing again
 */
public record PushMessage(
        String title, String body, String deepLink, String imageUrl, String series, String about) {
}
