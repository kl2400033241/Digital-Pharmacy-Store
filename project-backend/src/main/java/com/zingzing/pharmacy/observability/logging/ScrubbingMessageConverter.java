package com.zingzing.pharmacy.observability.logging;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.zingzing.pharmacy.observability.SecretScrubber;

/** Logback {@code %scrubbedMsg}: the formatted message with credentials and e-mail addresses masked. */
public class ScrubbingMessageConverter extends MessageConverter {

    @Override
    public String convert(ILoggingEvent event) {
        return SecretScrubber.scrub(super.convert(event));
    }
}
