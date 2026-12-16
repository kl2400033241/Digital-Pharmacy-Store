package com.zingzing.pharmacy.observability.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.CoreConstants;
import ch.qos.logback.core.LayoutBase;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.observability.SecretScrubber;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One JSON object per line for the rolling log file. Events from the structured
 * loggers ("pharmacy.http", "pharmacy.llm") are already JSON objects and are written
 * as they are; every other event is wrapped as
 * {timestamp, level, logger, requestId, message, exception}. All text is scrubbed.
 */
public class StructuredJsonLayout extends LayoutBase<ILoggingEvent> {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public String doLayout(ILoggingEvent event) {
        String message = SecretScrubber.scrub(event.getFormattedMessage());
        if (event.getLoggerName().startsWith("pharmacy.") && message != null && message.startsWith("{")
                && message.endsWith("}") && event.getThrowableProxy() == null) {
            return message + CoreConstants.LINE_SEPARATOR;
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString());
        line.put("level", event.getLevel().toString());
        line.put("logger", event.getLoggerName());
        String requestId = event.getMDCPropertyMap().get("requestId");
        if (requestId != null) {
            line.put("requestId", requestId);
        }
        line.put("message", message);
        IThrowableProxy tp = event.getThrowableProxy();
        if (tp != null) {
            line.put("exception", SecretScrubber.scrub(ThrowableProxyUtil.asString(tp)));
        }
        try {
            return MAPPER.writeValueAsString(line) + CoreConstants.LINE_SEPARATOR;
        } catch (JsonProcessingException e) {
            return "{\"level\":\"" + event.getLevel() + "\",\"message\":\"unserializable log event\"}"
                    + CoreConstants.LINE_SEPARATOR;
        }
    }
}
