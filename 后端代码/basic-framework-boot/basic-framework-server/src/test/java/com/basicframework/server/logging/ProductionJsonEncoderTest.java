package com.basicframework.server.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.xml.sax.InputSource;

import javax.xml.xpath.XPathFactory;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ProductionJsonEncoderTest {

    @Test
    void productionConsoleAndFileEncodeOneDelimitedEvent() throws Exception {
        var xpath = XPathFactory.newInstance().newXPath();
        for (String appender : new String[]{"STDOUT_JSON", "FILE_JSON"}) {
            String encoderClass;
            try (InputStream config = getClass().getResourceAsStream("/logback-spring.xml")) {
                encoderClass = xpath.evaluate("/configuration/springProfile[@name='prod']/appender[@name='"
                        + appender + "']/encoder/@class", new InputSource(config));
            }
            var encoder = Class.forName(encoderClass).asSubclass(ProductionJsonEncoder.class)
                    .getDeclaredConstructor().newInstance();
            var context = new LoggerContext();
            encoder.setContext(context);
            encoder.start();
            try {
                String fixture = "测试\" slash\\ newline\nreturn\rtab\tcontrol" + (char) 1;
                var error = new IllegalStateException(fixture);
                error.setStackTrace(IntStream.range(0, 15)
                        .mapToObj(i -> new StackTraceElement("Fixture", "frame" + i, "Fixture.java", i))
                        .toArray(StackTraceElement[]::new));
                var event = new LoggingEvent(getClass().getName(), context.getLogger("fixture.logger"),
                        Level.WARN, "{}", error, new Object[]{fixture});
                event.setCallerData(new StackTraceElement[]{error.getStackTrace()[9]});
                event.setTimeStamp(1_700_000_000_123L);
                event.setThreadName(fixture);
                event.setMDCPropertyMap(Map.of("traceId", fixture));
                JsonNode data = parseEvent(encoder.encode(event));
                assertEquals(8, data.size());
                String time = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSZ")
                        .withZone(ZoneId.systemDefault()).format(event.getInstant());
                assertTrue(time.equals(data.path("timestamp").textValue()), "event timestamp and offset");
                assertTrue("WARN".equals(data.path("level").textValue()), "level");
                assertTrue("fixture.logger".equals(data.path("logger").textValue()), "logger");
                assertTrue("9".equals(data.path("line").textValue()), "caller line as text");
                for (String field : new String[]{"message", "thread", "traceId"}) {
                    assertTrue(fixture.equals(data.path(field).textValue()), field + " should round-trip");
                }
                String stack = data.path("exception").asText();
                assertTrue(stack.contains(fixture) && stack.contains("Fixture.frame9(")
                        && !stack.contains("Fixture.frame10("), "extended stack depth");

                var plain = new LoggingEvent(getClass().getName(), context.getLogger("plain"),
                        Level.INFO, "fixture", null, null);
                plain.setCallerData(new StackTraceElement[0]);
                plain.setMDCPropertyMap(Map.of());
                JsonNode empty = parseEvent(encoder.encode(plain));
                assertTrue("?".equals(empty.path("line").textValue()), "absent caller");
                assertTrue("".equals(empty.path("traceId").textValue()), "absent trace ID");
                assertTrue("".equals(empty.path("exception").textValue()), "absent throwable");
            } finally {
                encoder.stop();
                context.stop();
            }
        }
    }

    private static JsonNode parseEvent(byte[] bytes) {
        String line = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(line.endsWith("\n") && line.indexOf('\n') == line.length() - 1 && line.indexOf('\r') < 0,
                "expected exactly one LF-terminated record");
        try {
            return new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(bytes);
        } catch (IOException ex) {
            return fail("record is not valid JSON");
        }
    }
}
