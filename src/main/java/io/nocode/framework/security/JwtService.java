package io.nocode.framework.security;

import com.nimbusds.jose.JOSEException;
import io.nocode.framework.config.DatabaseDescriptor;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Issues and verifies HMAC-SHA256 (HS256) JSON Web Tokens with Nimbus JOSE.
 *
 * <p>The signing key is derived with SHA-256 from {@code app.security.jwt.secret}, so any
 * configured secret has the 256-bit key length HS256 requires while still being verified
 * on startup. Outside embedded dev mode (an external database is configured) the secret
 * must be at least {@value #MIN_SECRET_LENGTH} characters and must not be the development
 * default; startup fails fast otherwise. Tokens are stateless: the subject is the username
 * and roles are informative claims, while current roles/permissions are always reloaded
 * from the database.
 */
@Service
public class JwtService {

    /** Minimum length for {@code app.security.jwt.secret} outside embedded dev mode. */
    public static final int MIN_SECRET_LENGTH = 32;

    /** The development default in {@code application.properties}; rejected outside embedded mode. */
    static final String DEV_DEFAULT_SECRET =
            "nocode-dev-only-jwt-secret-change-this-in-production-2f8c1a9e7b4d";

    private final MACSigner signer;

    private final MACVerifier verifier;

    private final Duration expiration;

    private final String issuer;

    public JwtService(
            @Value("${app.security.jwt.secret}") String secret,
            @Value("${app.security.jwt.expiration:8h}") Duration expiration,
            @Value("${app.security.jwt.issuer:no-code-framework}") String issuer,
            DatabaseDescriptor databaseDescriptor) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("app.security.jwt.secret must not be blank");
        }
        validateSecretStrength(secret, databaseDescriptor);
        if (expiration == null || expiration.isNegative() || expiration.isZero()) {
            throw new IllegalStateException("app.security.jwt.expiration must be a positive duration");
        }
        this.expiration = expiration;
        this.issuer = issuer;
        byte[] key = deriveKey(secret);
        try {
            this.signer = new MACSigner(key);
            this.verifier = new MACVerifier(key);
        } catch (JOSEException ex) {
            throw new IllegalStateException("Could not initialise the JWT signing key", ex);
        }
    }

    public Token issue(AuthenticatedUser user) {
        Instant now = Instant.now();
        Instant expiresAt = now.plus(expiration);
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject(user.username())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expiresAt))
                .jwtID(UUID.randomUUID().toString())
                .claim("uid", user.id().toString())
                .claim("roles", List.copyOf(user.roles()))
                .build();
        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.HS256)
                .type(JOSEObjectType.JWT)
                .build();
        SignedJWT jwt = new SignedJWT(header, claims);
        try {
            jwt.sign(signer);
        } catch (JOSEException ex) {
            throw new IllegalStateException("Could not sign the JWT", ex);
        }
        return new Token(jwt.serialize(), expiresAt);
    }

    /**
     * Verifies the signature, issuer and expiry, then returns the token subject (username).
     *
     * @throws JwtAuthenticationException if the token is invalid or expired
     */
    public String parseUsername(String token) {
        if (token == null || token.isBlank()) {
            throw new JwtAuthenticationException("Bearer token is missing.");
        }
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
                throw new JwtAuthenticationException("Unsupported token algorithm.");
            }
            if (!jwt.verify(verifier)) {
                throw new JwtAuthenticationException("Token signature is invalid.");
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (issuer != null && !issuer.isBlank() && !issuer.equals(claims.getIssuer())) {
                throw new JwtAuthenticationException("Token issuer is invalid.");
            }
            Date expirationTime = claims.getExpirationTime();
            if (expirationTime == null || expirationTime.toInstant().isBefore(Instant.now())) {
                throw new JwtAuthenticationException("Token has expired.");
            }
            String subject = claims.getSubject();
            if (subject == null || subject.isBlank()) {
                throw new JwtAuthenticationException("Token subject is missing.");
            }
            return subject;
        } catch (ParseException | JOSEException ex) {
            throw new JwtAuthenticationException("Token is malformed or invalid.", ex);
        }
    }

    public long expirationSeconds() {
        return expiration.toSeconds();
    }

    private static void validateSecretStrength(String secret, DatabaseDescriptor databaseDescriptor) {
        if (databaseDescriptor != null && databaseDescriptor.mode() == DatabaseDescriptor.Mode.EMBEDDED) {
            return;
        }
        String stripped = secret.strip();
        if (stripped.length() < MIN_SECRET_LENGTH || DEV_DEFAULT_SECRET.equals(stripped)) {
            throw new IllegalStateException(
                    "app.security.jwt.secret must be a random value of at least " + MIN_SECRET_LENGTH
                            + " characters and must not use the development default when running "
                            + "against an external database. Set the JWT_SECRET environment variable "
                            + "to a strong unique secret before deployment.");
        }
    }

    private static byte[] deriveKey(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required for JWT signing", ex);
        }
    }

    public record Token(String token, Instant expiresAt) {}
}
