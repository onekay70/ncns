package io.nocode.framework.security;

/** Generic login failure so callers cannot tell unknown users from wrong passwords. */
public class InvalidCredentialsException extends RuntimeException {

    public InvalidCredentialsException() {
        super("Invalid username or password.");
    }
}
