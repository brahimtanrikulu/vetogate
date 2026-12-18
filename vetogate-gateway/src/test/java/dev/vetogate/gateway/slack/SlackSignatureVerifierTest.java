package dev.vetogate.gateway.slack;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/** Unit tests for {@link SlackSignatureVerifier} using Slack's documented v0 signing vector. */
class SlackSignatureVerifierTest {

    private static final String DOC_SECRET = "8f742231b10e8888abcd99yyyzzz85a5";

    private static final String DOC_TIMESTAMP = "1531420618";

    private static final Instant DOC_INSTANT = Instant.ofEpochSecond(1531420618L);

    private static final byte[] DOC_BODY = ("token=xyzz0WbapA4vBCDEFasx0q6G"
            + "&team_id=T1DC2JH3J"
            + "&team_domain=testteamnow"
            + "&channel_id=G8PSS9T3V"
            + "&channel_name=foobar"
            + "&user_id=U2CERLKJA"
            + "&user_name=roadrunner"
            + "&command=%2Fwebhook-collect"
            + "&text="
            + "&response_url=https%3A%2F%2Fhooks.slack.com%2Fcommands%2FT1DC2JH3J%2F397700885554%2F96rGlfmibIGlgcZRskXaIFfN"
            + "&trigger_id=398738663015.47445629121.803a0bc887a14d10d2c447fce8b6703c")
            .getBytes(StandardCharsets.UTF_8);

    private static final String DOC_SIGNATURE =
            "v0=a2114d57b48eac39b9ad189dd8316235a7b4a8d21a10bd27519666489c69b503";

    @Test
    void acceptsSlackDocumentedExample() {
        SlackSignatureVerifier verifier = verifier(DOC_SECRET, Duration.ofMinutes(5), DOC_INSTANT);

        assertThat(verifier.verify(DOC_TIMESTAMP, DOC_SIGNATURE, DOC_BODY)).isTrue();
    }

    @Test
    void rejectsWrongSecret() {
        SlackSignatureVerifier verifier = verifier("wrong-secret-00000000000000000000",
                Duration.ofMinutes(5), DOC_INSTANT);

        assertThat(verifier.verify(DOC_TIMESTAMP, DOC_SIGNATURE, DOC_BODY)).isFalse();
    }

    @Test
    void rejectsTamperedBody() {
        SlackSignatureVerifier verifier = verifier(DOC_SECRET, Duration.ofMinutes(5), DOC_INSTANT);
        byte[] tampered = "payload=%7B%22tampered%22%3Atrue%7D".getBytes(StandardCharsets.UTF_8);

        assertThat(verifier.verify(DOC_TIMESTAMP, DOC_SIGNATURE, tampered)).isFalse();
    }

    @Test
    void rejectsStaleTimestamp() {
        Instant sixMinutesLater = DOC_INSTANT.plus(Duration.ofMinutes(5).plusSeconds(1));
        SlackSignatureVerifier verifier = verifier(DOC_SECRET, Duration.ofMinutes(5), sixMinutesLater);

        assertThat(verifier.verify(DOC_TIMESTAMP, DOC_SIGNATURE, DOC_BODY)).isFalse();
    }

    @Test
    void rejectsFutureTimestampBeyondMaxSkew() {
        Instant sixMinutesEarlier = DOC_INSTANT.minus(Duration.ofMinutes(5).plusSeconds(1));
        SlackSignatureVerifier verifier = verifier(DOC_SECRET, Duration.ofMinutes(5), sixMinutesEarlier);

        assertThat(verifier.verify(DOC_TIMESTAMP, DOC_SIGNATURE, DOC_BODY)).isFalse();
    }

    @Test
    void rejectsMissingOrMalformedHeaders() {
        SlackSignatureVerifier verifier = verifier(DOC_SECRET, Duration.ofMinutes(5), DOC_INSTANT);

        assertThat(verifier.verify(null, DOC_SIGNATURE, DOC_BODY)).isFalse();
        assertThat(verifier.verify("   ", DOC_SIGNATURE, DOC_BODY)).isFalse();
        assertThat(verifier.verify(DOC_TIMESTAMP, null, DOC_BODY)).isFalse();
        assertThat(verifier.verify(DOC_TIMESTAMP, "   ", DOC_BODY)).isFalse();
        assertThat(verifier.verify("not-a-number", DOC_SIGNATURE, DOC_BODY)).isFalse();
        assertThat(verifier.verify(DOC_TIMESTAMP, DOC_SIGNATURE.substring(3), DOC_BODY)).isFalse();
        assertThat(verifier.verify(DOC_TIMESTAMP, DOC_SIGNATURE, null)).isFalse();
    }

    private static SlackSignatureVerifier verifier(String secret, Duration maxClockSkew, Instant now) {
        SlackProperties properties = new SlackProperties(
                true,
                "xoxb-test-token",
                secret,
                "C_TEST",
                SlackProperties.DEFAULT_API_BASE_URL,
                maxClockSkew,
                false,
                Map.of("U1", "mehmet"));
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);
        return new SlackSignatureVerifier(properties, Optional.of(fixedClock));
    }
}
