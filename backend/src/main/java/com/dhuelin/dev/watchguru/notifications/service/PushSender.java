package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;

/** Hands a message to the platform's push service. */
public interface PushSender {

    /**
     * Whether a message to such a device can be sent at all. False while this
     * deployment has no credentials for the platform: nothing is announced
     * there then, and the apps do not offer what cannot arrive (#422).
     */
    boolean reaches(DevicePlatform platform);

    Result send(DeviceToken device, PushMessage message);

    /**
     * What the push service said.
     *
     * <p>{@link #TOKEN_INVALID} is the one that changes state: the app has
     * been uninstalled, and the row must go, or every future scan wastes a
     * call on hardware that will never answer.
     */
    enum Result {
        DELIVERED,
        TEMPORARY_FAILURE,
        TOKEN_INVALID
    }
}
