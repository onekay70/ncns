package io.nocode.framework.ai;

import io.nocode.framework.metadata.BlueprintRules;
import io.nocode.framework.metadata.ModuleBlueprint;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Generates draft module blueprints from an English or Bahasa Melayu prompt.
 *
 * <p>When {@code ai.api.url} is configured, the prompt is sent to an OpenAI-compatible
 * chat-completions API (OpenAI, Ollama's {@code /v1} endpoint, vLLM, LM Studio, ...) with
 * Spring's {@link RestClient}. The reply is parsed into a {@link ModuleBlueprint} and
 * validated with the same rules as {@code POST /api/sys/modules}; a reply that is not valid
 * JSON or fails validation is retried once with the reason fed back to the model.
 *
 * <p>When {@code ai.api.url} is blank, the built-in keyword generator
 * ({@link AiBlueprintGenerator}) answers instead and marks the draft {@code simulated}.
 */
@Service
public class AiGeneratorService {

    static final int MAX_ATTEMPTS = 2;

    private static final Logger log = LoggerFactory.getLogger(AiGeneratorService.class);

    private static final String CHAT_COMPLETIONS_SUFFIX = "/chat/completions";

    private static final int MAX_FEEDBACK_DETAIL = 400;

    private static final int MAX_ERRORS_IN_FEEDBACK = 8;

    private static final int MAX_ASSISTANT_ECHO = 6000;

    /** Strict instructions that pin the model to the blueprint DTO and validator rules. */
    static final String SYSTEM_PROMPT = """
            You are the blueprint generator for a NoCode Framework. Convert the user's app description (English or Bahasa Melayu) into exactly ONE module blueprint as raw JSON.

            OUTPUT FORMAT
            - Reply with ONLY the raw JSON object. No markdown, no code fences, no comments, no explanation before or after the JSON.
            - The JSON must follow this exact shape (omit optional keys that are not needed):
            {
              "moduleName": "snake_case_name",
              "label": "Display label",
              "softDelete": true,
              "fields": [
                {
                  "name": "snake_case_column",
                  "label": "Display label",
                  "type": "string",
                  "required": true,
                  "unique": false,
                  "defaultValue": null,
                  "maxLength": 120,
                  "options": null,
                  "relationModule": null,
                  "relationDisplayField": null
                }
              ]
            }
            - Allowed module keys are only: moduleName, label, softDelete, fields. Allowed field keys are only: name, label, type, required, unique, defaultValue, maxLength, options, relationModule, relationDisplayField. Never invent other keys.
            - `fields` must contain between 1 and 200 field objects. Every field needs name, label and type.

            MODULE RULES
            - `moduleName`: 2-47 characters, lowercase snake_case starting with a letter (a-z, 0-9 and underscore only), singular noun. The database table will be "app_" + moduleName.
            - `label`: required, 1-160 characters, in the language of the prompt.
            - `softDelete`: true unless the user explicitly asks for permanent deletion.

            FIELD RULES
            - `name`: 2-51 characters, lowercase snake_case starting with a letter (a-z, 0-9 and underscore only), unique inside the module. NEVER use these audit column names: id, created_at, updated_at, deleted_at, ctid, xmin, xmax, cmin, cmax, tableoid.
            - `label`: required, 1-160 characters, in the language of the prompt.
            - `type`: must be exactly one of: "string", "text", "integer", "decimal", "boolean", "date", "datetime", "jsonb", "file", "image", "relation".
              * "string": short text, codes, names, emails, phone numbers, statuses and dropdown choices.
              * "text": long text such as descriptions, notes, remarks and addresses.
              * "integer": whole numbers such as counts, quantities and ratings.
              * "decimal": money, prices, percentages, weights and measurements.
              * "boolean": yes/no flags such as active, paid or approved.
              * "date": calendar dates; "datetime": date and time.
              * "jsonb": structured data; jsonb fields can never be unique and have no options or maxLength.
              * "file": a downloadable document upload (PDF, PNG, JPG, DOCX or XLSX, up to 10 MB); it must not have options or defaultValue.
              * "image": an image upload (PNG or JPG, up to 10 MB); it must not have options or defaultValue.
              * "relation": a link to another module; it requires `relationModule` (a valid module name, same rules as moduleName) and must not have options, defaultValue or maxLength. It may also set `relationDisplayField`: an optional string/text field name in the target module used as the dropdown label (for example "name" or "nama").
              * There is no "select" type: for a dropdown use "string" (or "integer"/"decimal") with a non-empty `options` array.
            - `required`: true only for fields that must always be present (for example a code, name or key number); otherwise false.
            - `unique`: true only for identifiers such as code, email or invoice number; never for jsonb.
            - `maxLength`: whole number from 1 to 10000, allowed ONLY for "string" and "text"; omit it for every other type.
            - `options`: a JSON array of 2-20 choices, only for string, text, integer, decimal, boolean, date and datetime fields (never for jsonb, file, image or relation). Use plain values like ["draft", "approved", "rejected"] or objects like [{"value": "draft", "label": "Draft"}]. If a field has options and a defaultValue, the defaultValue must be one of the options.
            - `defaultValue`: must match the field type, or be omitted: string/text -> JSON string not longer than maxLength; integer -> whole JSON number; decimal -> JSON number; boolean -> true or false; date -> "YYYY-MM-DD"; datetime -> ISO-8601 with a time zone such as "2026-12-16T08:00:00Z"; jsonb -> JSON object or array.

            CONTENT RULES
            - Create fields for everything the user names, plus only clearly implied fields (for example a status for approvals, an active flag for master data, an attachment for documents). Do not add unrelated fields.
            - Prefer 4-15 focused fields. Include a short identifier (code/kod) and a name when individual records need to be identified.
            - Keep field names lowercase snake_case using the words of the prompt; write labels and option labels in the prompt's language.
            - The reply is parsed by a strict JSON parser, so output nothing except the JSON object.
            """;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final AiBlueprintGenerator localGenerator;
    private final String endpoint;
    private final String model;

    public AiGeneratorService(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            AiBlueprintGenerator localGenerator,
            @Value("${ai.api.url:}") String apiUrl,
            @Value("${ai.api.key:}") String apiKey,
            @Value("${ai.api.model:}") String apiModel) {
        this.objectMapper = objectMapper;
        this.localGenerator = localGenerator;
        String resolvedEndpoint = resolveEndpoint(apiUrl);
        if (resolvedEndpoint == null) {
            this.restClient = null;
            this.endpoint = null;
            this.model = null;
        } else {
            String configuredModel = apiModel == null ? "" : apiModel.trim();
            if (configuredModel.isEmpty()) {
                throw new IllegalStateException(
                        "ai.api.model must be set when ai.api.url is configured");
            }
            RestClient.Builder builder = restClientBuilder.clone();
            if (apiKey != null && !apiKey.isBlank()) {
                builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey.trim());
            }
            this.restClient = builder.build();
            this.endpoint = resolvedEndpoint;
            this.model = configuredModel;
            log.info("AI App Generator: using configured model '{}' for chat completions", configuredModel);
        }
    }

    /** Generates a draft blueprint from a plain English or Bahasa Melayu description. */
    public Generation generate(String rawPrompt) {
        String prompt = AiBlueprintGenerator.normalizePrompt(rawPrompt);
        if (restClient == null) {
            AiBlueprintGenerator.Generation local = localGenerator.generate(prompt);
            return new Generation(local.blueprint(), local.summary(), true, null);
        }
        return generateWithModel(prompt);
    }

    /** {@code true} when an LLM endpoint is configured; {@code false} for the local generator. */
    public boolean usesModel() {
        return restClient != null;
    }

    private Generation generateWithModel(String prompt) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatMessage("system", SYSTEM_PROMPT));
        messages.add(new ChatMessage("user", prompt));

        List<String> rejections = new ArrayList<>();
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            String reply = requestCompletion(messages);
            Attempt result = toBlueprint(reply);
            if (result.blueprint() != null) {
                ModuleBlueprint blueprint = result.blueprint();
                String summary = "Draft blueprint '" + blueprint.moduleName() + "' with "
                        + blueprint.fields().size() + " field(s) generated by " + model
                        + ". Review it in App Studio before deploying.";
                return new Generation(blueprint, summary, false, model);
            }
            rejections.add(result.problem());
            String previous = reply == null ? "" : reply.trim();
            if (!previous.isEmpty()) {
                messages.add(new ChatMessage("assistant", truncate(previous, MAX_ASSISTANT_ECHO)));
            }
            messages.add(new ChatMessage("user", retryInstruction(result.problem())));
        }
        throw new AiGenerationException("The AI model '" + model
                + "' did not return a valid module blueprint after " + MAX_ATTEMPTS
                + " attempts: " + rejections.getLast());
    }

    /** Parses one model reply and validates it against the blueprint rules. */
    private Attempt toBlueprint(String reply) {
        String json = extractJsonObject(reply);
        if (json == null) {
            return Attempt.invalid("the reply did not contain a JSON object");
        }
        ModuleBlueprint blueprint;
        try {
            blueprint = objectMapper.readValue(json, ModuleBlueprint.class);
        } catch (JacksonException ex) {
            return Attempt.invalid("the reply was not valid JSON for a module blueprint ("
                    + jacksonDetail(ex) + ")");
        }
        if (blueprint == null) {
            return Attempt.invalid("the reply was empty");
        }
        List<String> errors = BlueprintRules.validationErrors(blueprint);
        if (!errors.isEmpty()) {
            List<String> shown = errors.size() > MAX_ERRORS_IN_FEEDBACK
                    ? errors.subList(0, MAX_ERRORS_IN_FEEDBACK)
                    : errors;
            String suffix = errors.size() > MAX_ERRORS_IN_FEEDBACK
                    ? "; ... (" + errors.size() + " errors in total)"
                    : "";
            return Attempt.invalid("the blueprint failed validation: "
                    + String.join("; ", shown) + suffix);
        }
        return new Attempt(blueprint, null);
    }

    private String requestCompletion(List<ChatMessage> messages) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);

        String payload;
        try {
            payload = objectMapper.writeValueAsString(body);
        } catch (JacksonException ex) {
            throw new AiGenerationException("The AI request could not be encoded as JSON.");
        }

        byte[] responseBytes;
        try {
            responseBytes = restClient.post()
                    .uri(endpoint)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(payload.getBytes(StandardCharsets.UTF_8))
                    .retrieve()
                    .body(byte[].class);
        } catch (RestClientResponseException ex) {
            throw new AiGenerationException("The AI provider rejected the request (HTTP "
                    + ex.getStatusCode().value() + ")" + providerDetail(ex.getResponseBodyAsString()));
        } catch (ResourceAccessException ex) {
            throw new AiGenerationException(
                    "Could not reach the AI provider. Check ai.api.url and that the model server is running.");
        } catch (RestClientException ex) {
            throw new AiGenerationException("The request to the AI provider failed: "
                    + truncate(oneLine(ex.getMessage()), 200));
        }

        if (responseBytes == null || responseBytes.length == 0) {
            throw new AiGenerationException("The AI provider returned an empty response.");
        }
        String responseBody = new String(responseBytes, StandardCharsets.UTF_8);
        JsonNode root;
        try {
            root = objectMapper.readTree(responseBody);
        } catch (JacksonException ex) {
            throw new AiGenerationException("The AI provider returned a response that was not JSON. "
                    + "Check that ai.api.url points at an OpenAI-compatible chat-completions endpoint.");
        }
        JsonNode content = root.path("choices").path(0).path("message").path("content");
        if (!content.isString()) {
            throw new AiGenerationException(
                    "The AI provider response did not contain choices[0].message.content.");
        }
        return content.stringValue();
    }

    /**
     * Extracts the JSON object from a model reply. The system prompt forbids markdown and
     * prose, but small models often wrap JSON in a code fence or add a sentence, so the
     * outermost object is recovered before parsing.
     */
    static String extractJsonObject(String content) {
        if (content == null) {
            return null;
        }
        String text = content.trim();
        if (text.startsWith("```")) {
            int firstLineEnd = text.indexOf('\n');
            if (firstLineEnd >= 0) {
                text = text.substring(firstLineEnd + 1);
            }
            int closingFence = text.lastIndexOf("```");
            if (closingFence >= 0) {
                text = text.substring(0, closingFence);
            }
            text = text.trim();
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }

    /** Resolves {@code ai.api.url} to the full chat-completions URL; blank disables the model. */
    static String resolveEndpoint(String apiUrl) {
        if (apiUrl == null || apiUrl.isBlank()) {
            return null;
        }
        String base = apiUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.isEmpty()) {
            return null;
        }
        String endpoint = base.endsWith(CHAT_COMPLETIONS_SUFFIX) ? base : base + CHAT_COMPLETIONS_SUFFIX;
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("ai.api.url is not a valid URL");
        }
        String scheme = uri.getScheme();
        if (scheme == null || uri.getHost() == null
                || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IllegalStateException("ai.api.url must be an absolute http:// or https:// URL");
        }
        return endpoint;
    }

    private static String retryInstruction(String problem) {
        return "Your previous reply was rejected: " + truncate(problem, MAX_FEEDBACK_DETAIL)
                + ". Reply again with ONLY the corrected raw JSON object (no markdown fences, no prose) "
                + "that follows every rule in the system instructions.";
    }

    private static String providerDetail(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return ".";
        }
        String message = null;
        try {
            JsonNode root = new ObjectMapper().readTree(responseBody);
            JsonNode error = root.path("error");
            if (error.isString()) {
                message = error.stringValue();
            } else if (error.path("message").isString()) {
                message = error.path("message").stringValue();
            } else if (root.path("message").isString()) {
                message = root.path("message").stringValue();
            }
        } catch (JacksonException ignored) {
            // Not JSON; fall back to the raw body below.
        }
        if (message == null || message.isBlank()) {
            message = responseBody;
        }
        return ": " + truncate(oneLine(message), 240);
    }

    private static String jacksonDetail(JacksonException ex) {
        String message = ex.getOriginalMessage();
        if (message == null || message.isBlank()) {
            message = ex.getMessage();
        }
        return truncate(oneLine(message), 200);
    }

    private static String oneLine(String value) {
        return value == null ? "" : value.replaceAll("\\s+", " ").trim();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    /** One chat message in an OpenAI-compatible request. */
    record ChatMessage(String role, String content) {}

    private record Attempt(ModuleBlueprint blueprint, String problem) {

        static Attempt invalid(String problem) {
            return new Attempt(null, problem);
        }
    }

    /** Generated blueprint plus provenance for the workspace UI. */
    public record Generation(ModuleBlueprint blueprint, String summary, boolean simulated, String model) {}
}
