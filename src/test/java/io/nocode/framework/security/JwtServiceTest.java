package io.nocode.framework.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.nocode.framework.config.DatabaseDescriptor;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

    private static final DatabaseDescriptor EMBEDDED = new DatabaseDescriptor(
            DatabaseDescriptor.Mode.EMBEDDED, null, "./data/pgdata");

    private static final DatabaseDescriptor EXTERNAL = new DatabaseDescriptor(
            DatabaseDescriptor.Mode.EXTERNAL, "jdbc:postgresql://db.example:5432/app", null);

    private static final String STRONG_SECRET = "unit-test-secret-0123456789abcdef-XYZ";

    @Test
    void embeddedDevModeAcceptsTheDevDefaultSecret() {
        JwtService jwt = new JwtService(
                JwtService.DEV_DEFAULT_SECRET, Duration.ofHours(8), "no-code-framework", EMBEDDED);

        JwtService.Token token = jwt.issue(user());

        assertThat(jwt.parseUsername(token.token())).isEqualTo("alice");
    }

    @Test
    void externalModeAcceptsAStrongSecret() {
        JwtService jwt = new JwtService(
                STRONG_SECRET, Duration.ofHours(8), "no-code-framework", EXTERNAL);

        JwtService.Token token = jwt.issue(user());

        assertThat(jwt.parseUsername(token.token())).isEqualTo("alice");
    }

    @Test
    void externalModeRejectsTheDevDefaultSecret() {
        assertThatThrownBy(() -> new JwtService(
                JwtService.DEV_DEFAULT_SECRET, Duration.ofHours(8), "no-code-framework", EXTERNAL))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }

    @Test
    void externalModeRejectsShortSecrets() {
        String thirtyOneChars = "a".repeat(31);
        assertThatThrownBy(() -> new JwtService(
                thirtyOneChars, Duration.ofHours(8), "no-code-framework", EXTERNAL))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(String.valueOf(JwtService.MIN_SECRET_LENGTH));

        assertThatThrownBy(() -> new JwtService(
                "   short-secret   ", Duration.ofHours(8), "no-code-framework", EXTERNAL))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void blankSecretIsRejectedInEveryMode() {
        assertThatThrownBy(() -> new JwtService(
                "   ", Duration.ofHours(8), "no-code-framework", EMBEDDED))
                .isInstanceOf(IllegalStateException.class);
    }

    private static AuthenticatedUser user() {
        return new AuthenticatedUser(
                UUID.randomUUID(),
                "alice",
                "Alice Example",
                "alice@example.test",
                true,
                List.of("SUPER_ADMIN"),
                true,
                Map.of());
    }
}
