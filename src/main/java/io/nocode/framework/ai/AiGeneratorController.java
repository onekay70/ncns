package io.nocode.framework.ai;

import io.nocode.framework.ai.AiGeneratorService.Generation;
import io.nocode.framework.metadata.ModuleBlueprint;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Draft blueprint generation for the AI App Generator dialog.
 *
 * <p>{@code POST /api/sys/ai-generate} accepts {@code {"prompt": "..."}} and returns
 * {@code {blueprint, summary, simulated, model}}. The blueprint has already passed the
 * same validation rules as {@code POST /api/sys/modules}, but it is only a draft: nothing
 * is persisted until the user deploys it from App Studio.
 *
 * <p>When {@code ai.api.url} is configured the draft comes from an OpenAI-compatible LLM
 * ({@code simulated: false}, {@code model} set to the configured model name). Otherwise
 * the local keyword-based generator answers and {@code simulated} is {@code true}.
 */
@RestController
@RequestMapping("/api/sys")
public class AiGeneratorController {

    private final AiGeneratorService generatorService;

    public AiGeneratorController(AiGeneratorService generatorService) {
        this.generatorService = generatorService;
    }

    @PostMapping(
            path = "/ai-generate",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public AiGenerateResponse generate(@RequestBody(required = false) GenerateRequest request) {
        String prompt = request == null ? null : request.prompt();
        Generation generation = generatorService.generate(prompt);
        return new AiGenerateResponse(
                generation.blueprint(),
                generation.summary(),
                generation.simulated(),
                generation.model());
    }

    @ExceptionHandler(AiPromptException.class)
    public ResponseEntity<ProblemDetail> handleInvalidPrompt(
            AiPromptException ex,
            HttpServletRequest request) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "Invalid generation prompt", ex.getMessage(), request);
        problem.setProperty("errors", List.of(ex.getMessage()));
        return ResponseEntity.badRequest().body(problem);
    }

    @ExceptionHandler(AiGenerationException.class)
    public ResponseEntity<ProblemDetail> handleGenerationFailure(
            AiGenerationException ex,
            HttpServletRequest request) {
        ProblemDetail problem = problem(HttpStatus.BAD_GATEWAY, "AI generation failed", ex.getMessage(), request);
        problem.setProperty("errors", List.of(ex.getMessage()));
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(problem);
    }

    private static ProblemDetail problem(
            HttpStatus status, String title, String detail, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setInstance(URI.create(request.getRequestURI()));
        return problem;
    }

    /** Request body for {@code POST /api/sys/ai-generate}. */
    public record GenerateRequest(String prompt) {}

    /**
     * Response for {@code POST /api/sys/ai-generate}.
     *
     * @param blueprint draft module blueprint that can be loaded into App Studio
     * @param summary short explanation of how the draft was produced
     * @param simulated {@code true} when the local keyword-based generator answered instead of an LLM
     * @param model configured model name that produced the draft, or {@code null} for the local generator
     */
    public record AiGenerateResponse(ModuleBlueprint blueprint, String summary, boolean simulated, String model) {}
}
