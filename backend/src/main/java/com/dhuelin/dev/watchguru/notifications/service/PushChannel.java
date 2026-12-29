package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;

/** One platform's push service: {@link ApnsChannel} or {@link FcmChannel}. */
interface PushChannel {

    DevicePlatform platform();

    /** Whether its credentials are here and readable. */
    boolean isConfigured();

    PushSender.Result send(DeviceToken device, PushMessage message);
}
