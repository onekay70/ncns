package io.nocode.framework.ai;

/**
 * Raised when the configured AI provider cannot produce a usable blueprint: the provider
 * is unreachable, rejects the request, or still returns an unusable reply after the retry.
 */
public class AiGenerationException extends RuntimeException {

    public AiGenerationException(String message) {
        super(message);
    }
}
