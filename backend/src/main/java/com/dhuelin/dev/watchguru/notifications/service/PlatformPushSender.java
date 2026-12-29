package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Sends each device its message through the push service of its platform. */
@Component
class PlatformPushSender implements PushSender {

    private final Map<DevicePlatform, PushChannel> channels = new EnumMap<>(DevicePlatform.class);

    PlatformPushSender(List<PushChannel> channels) {
        channels.stream()
                .filter(PushChannel::isConfigured)
                .forEach(channel -> this.channels.put(channel.platform(), channel));
    }

    @Override
    public boolean reaches(DevicePlatform platform) {
        return channels.containsKey(platform);
    }

    @Override
    public Result send(DeviceToken device, PushMessage message) {
        PushChannel channel = channels.get(device.getPlatform());
        return channel == null ? Result.TEMPORARY_FAILURE : channel.send(device, message);
    }
}
