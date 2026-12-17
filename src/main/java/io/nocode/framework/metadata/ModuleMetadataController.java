package io.nocode.framework.metadata;

import java.net.URI;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST API for module blueprints.
 *
 * <ul>
 *   <li>{@code GET  /api/sys/modules} lists every module.</li>
 *   <li>{@code GET  /api/sys/modules/{moduleName}} returns one module.</li>
 *   <li>{@code POST /api/sys/modules} creates (201) or updates (200) a module.</li>
 * </ul>
 */
@RestController
@RequestMapping(path = "/api/sys/modules", produces = MediaType.APPLICATION_JSON_VALUE)
public class ModuleMetadataController {

    private final MetadataService metadataService;

    public ModuleMetadataController(MetadataService metadataService) {
        this.metadataService = metadataService;
    }

    @GetMapping
    public List<ModuleSchema> listModules() {
        return metadataService.listModules();
    }

    @GetMapping("/{moduleName}")
    public ModuleSchema getModule(@PathVariable String moduleName) {
        return metadataService.getModule(moduleName);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ModuleSchema> saveModule(@RequestBody ModuleBlueprint blueprint) {
        MetadataService.SaveResult result = metadataService.saveModule(blueprint);
        if (result.created()) {
            URI location = URI.create("/api/sys/modules/" + result.module().moduleName());
            return ResponseEntity.created(location).body(result.module());
        }
        return ResponseEntity.ok(result.module());
    }
}
