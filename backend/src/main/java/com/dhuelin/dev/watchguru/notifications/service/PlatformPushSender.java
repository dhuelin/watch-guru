package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.notifications.domain.DeviceToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Sends each device its message through the push service of its platform, and
 * leaves a service alone for a while once it has stopped answering.
 */
@Component
class PlatformPushSender implements PushSender {

    private static final Logger log = LoggerFactory.getLogger(PlatformPushSender.class);

    /** Messages in a row without an answer. One alone is a hiccup. */
    static final int FAILURES_BEFORE_PAUSE = 3;
    /** Longer than what is left of a scan, shorter than the hour to the next. */
    static final Duration PAUSE = Duration.ofMinutes(30);

    private final Map<DevicePlatform, Line> lines = new EnumMap<>(DevicePlatform.class);
    private final Clock clock;

    PlatformPushSender(List<PushChannel> channels, Clock clock) {
        this.clock = clock;
        channels.stream()
                .filter(PushChannel::isConfigured)
                .forEach(channel -> this.lines.put(channel.platform(), new Line(channel)));
    }

    @Override
    public boolean reaches(DevicePlatform platform) {
        return lines.containsKey(platform);
    }

    @Override
    public boolean available(DevicePlatform platform) {
        Line line = lines.get(platform);
        return line != null && line.isOpen(clock.instant());
    }

    @Override
    public Result send(DeviceToken device, PushMessage message) {
        Line line = lines.get(device.getPlatform());
        if (line == null || !line.isOpen(clock.instant())) {
            return Result.UNAVAILABLE;
        }
        Result result = line.channel.send(device, message);
        if (line.pausesAfter(result, clock.instant())) {
            log.warn("The push service for {} does not answer; left alone for {} minutes",
                    device.getPlatform(), PAUSE.toMinutes());
        }
        return result;
    }

    /** One platform's service and how it has been answering. */
    private static final class Line {
        private final PushChannel channel;
        private int failures;
        private Instant pausedUntil = Instant.MIN;

        Line(PushChannel channel) {
            this.channel = channel;
        }

        synchronized boolean isOpen(Instant now) {
            return !now.isBefore(pausedUntil);
        }

        synchronized boolean pausesAfter(Result result, Instant now) {
            if (result != Result.UNAVAILABLE) {
                failures = 0;
                return false;
            }
            if (++failures < FAILURES_BEFORE_PAUSE) {
                return false;
            }
            failures = 0;
            pausedUntil = now.plus(PAUSE);
            return true;
        }
    }
}
