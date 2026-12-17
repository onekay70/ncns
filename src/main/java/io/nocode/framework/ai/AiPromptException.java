package io.nocode.framework.ai;

/**
 * Raised when an AI generation prompt is missing or unusable.
 */
public class AiPromptException extends RuntimeException {

    public AiPromptException(String message) {
        super(message);
    }
}
