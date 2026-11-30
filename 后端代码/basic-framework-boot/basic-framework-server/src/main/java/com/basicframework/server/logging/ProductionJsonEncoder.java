package com.basicframework.server.logging;

import ch.qos.logback.classic.pattern.ExtendedThrowableProxyConverter;
import ch.qos.logback.classic.pattern.LineOfCallerConverter;
import ch.qos.logback.classic.pattern.TargetLengthBasedClassNameAbbreviator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.encoder.EncoderBase;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** The production collector consumes one UTF-8 JSON object per line. */
public final class ProductionJsonEncoder extends EncoderBase<ILoggingEvent> {

    private final JsonFactory jsonFactory = new JsonFactory();
    private final DateTimeFormatter timestamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.ROOT)
            .withZone(ZoneId.systemDefault());
    private final TargetLengthBasedClassNameAbbreviator loggerName = new TargetLengthBasedClassNameAbbreviator(50);
    private final LineOfCallerConverter line = new LineOfCallerConverter();
    private final ExtendedThrowableProxyConverter exception = new ExtendedThrowableProxyConverter();

    @Override
    public void start() {
        exception.setContext(getContext());
        exception.setOptionList(List.of("10"));
        exception.start();
        super.start();
    }

    @Override
    public void stop() {
        exception.stop();
        super.stop();
    }

    @Override
    public byte[] encode(ILoggingEvent event) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JsonGenerator json = jsonFactory.createGenerator(bytes)) {
            json.writeStartObject();
            json.writeStringField("timestamp", timestamp.format(Instant.ofEpochMilli(event.getTimeStamp())));
            json.writeStringField("traceId", event.getMDCPropertyMap().getOrDefault("traceId", ""));
            json.writeStringField("level", event.getLevel().toString());
            json.writeStringField("thread", event.getThreadName());
            json.writeStringField("logger", loggerName.abbreviate(event.getLoggerName()));
            json.writeStringField("line", line.convert(event));
            json.writeStringField("message", String.valueOf(event.getFormattedMessage()));
            json.writeStringField("exception", exception.convert(event));
            json.writeEndObject();
            json.writeRaw('\n');
        } catch (IOException ex) {
            addError("Could not encode JSON log event");
            return new byte[0];
        }
        return bytes.toByteArray();
    }

    @Override
    public byte[] headerBytes() {
        return null;
    }

    @Override
    public byte[] footerBytes() {
        return null;
    }
}
