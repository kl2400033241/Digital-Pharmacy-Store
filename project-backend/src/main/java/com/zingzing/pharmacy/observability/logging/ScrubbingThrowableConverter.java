package com.zingzing.pharmacy.observability.logging;

import ch.qos.logback.classic.pattern.ExtendedThrowableProxyConverter;
import ch.qos.logback.classic.spi.IThrowableProxy;
import com.zingzing.pharmacy.observability.SecretScrubber;

/** Logback {@code %scrubbedEx}: stack traces with credentials masked from exception messages. */
public class ScrubbingThrowableConverter extends ExtendedThrowableProxyConverter {

    @Override
    protected String throwableProxyToString(IThrowableProxy tp) {
        return SecretScrubber.scrub(super.throwableProxyToString(tp));
    }
}
