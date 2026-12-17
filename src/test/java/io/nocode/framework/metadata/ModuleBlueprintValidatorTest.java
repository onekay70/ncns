package io.nocode.framework.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import io.nocode.framework.metadata.ModuleBlueprint.FieldBlueprint;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedField;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedModuleBlueprint;
import io.nocode.framework.metadata.ModuleBlueprintValidator.ValidatedTransition;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ModuleBlueprintValidatorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void normalizesValidBlueprintAndFieldDefaults() {
        ModuleBlueprint raw = new ModuleBlueprint(
                "vendor_lokal",
                "  Vendor Lokal  ",
                false,
                List.of(new FieldBlueprint(
                        "nama", "  Nama Vendor  ", "String", null, null, null, null, null, null, null)));

        ValidatedModuleBlueprint validated = ModuleBlueprintValidator.validate(raw);

        assertThat(validated.moduleName()).isEqualTo("vendor_lokal");
        assertThat(validated.tableName()).isEqualTo("app_vendor_lokal");
        assertThat(validated.label()).isEqualTo("Vendor Lokal");
        assertThat(validated.softDelete()).isFalse();

        ValidatedField field = validated.fields().getFirst();
        assertThat(field.name()).isEqualTo("nama");
        assertThat(field.label()).isEqualTo("Nama Vendor");
        assertThat(field.type()).isEqualTo(FieldType.STRING);
        assertThat(field.required()).isFalse();
        assertThat(field.unique()).isFalse();
        assertThat(field.maxLength()).isNull();
        assertThat(field.defaultValue()).isNull();
        assertThat(field.options().isEmpty()).isTrue();
        assertThat(field.relationModule()).isNull();
    }

    @Test
    void samplePayloadParsesAndValidates() throws Exception {
        Path sample = Path.of("samples", "permohonan-vendor.json");
        assertThat(sample).exists();
        ModuleBlueprint blueprint = MAPPER.treeToValue(
                MAPPER.readTree(Files.readString(sample)), ModuleBlueprint.class);

        ValidatedModuleBlueprint validated = ModuleBlueprintValidator.validate(blueprint);

        assertThat(validated.moduleName()).isEqualTo("permohonan_vendor");
        assertThat(validated.tableName()).isEqualTo("app_permohonan_vendor");
        assertThat(validated.softDelete()).isTrue();
        assertThat(validated.fields()).hasSize(13);
        assertThat(validated.fields()).extracting(ValidatedField::type)
                .contains(FieldType.values());

        ValidatedField nomor = validated.fields().getFirst();
        assertThat(nomor.name()).isEqualTo("nomor_registrasi");
        assertThat(nomor.required()).isTrue();
        assertThat(nomor.unique()).isTrue();
        assertThat(nomor.maxLength()).isEqualTo(40);

        ValidatedField relation = validated.fields().getLast();
        assertThat(relation.type()).isEqualTo(FieldType.RELATION);
        assertThat(relation.relationModule()).isEqualTo("permohonan_vendor");
        assertThat(relation.required()).isFalse();
        assertThat(relation.relationDisplayField()).isEqualTo("nama_vendor");

        assertThat(validated.workflow()).isNotNull();
        assertThat(validated.workflow().initialStatus()).isEqualTo("DRAFT");
        assertThat(validated.workflow().transitions()).hasSize(3);
        assertThat(validated.workflow().transitions())
                .extracting(ModuleBlueprintValidator.ValidatedTransition::action)
                .containsExactly("SUBMIT", "APPROVE", "REJECT");
        assertThat(validated.workflow().transitions().getLast().requireRemarks()).isTrue();
        assertThat(validated.workflow().transitions().getLast().allowedRoles())
                .containsExactly("APPROVER", "SUPER_ADMIN");
    }

    @Test
    void validatesWorkflowTransitionsAndAllowsDisabling() throws Exception {
        String base = """
                {
                  "moduleName": "cuti",
                  "label": "Cuti",
                  "softDelete": true,
                  "fields": [{"name": "nama", "label": "Nama", "type": "string"}],
                  "workflow": {
                    "initialStatus": "DRAFT",
                    "transitions": [
                      {"action": "SUBMIT", "label": "Hantar", "from": "DRAFT", "to": "PENDING",
                       "allowedRoles": ["MAKER", "SUPER_ADMIN"]},
                      {"action": "APPROVE", "label": "Lulus", "from": "PENDING", "to": "APPROVED",
                       "allowedRoles": ["APPROVER"], "requireRemarks": true}
                    ]
                  }
                }
                """;
        ValidatedModuleBlueprint validated = ModuleBlueprintValidator.validate(
                MAPPER.treeToValue(MAPPER.readTree(base), ModuleBlueprint.class));
        assertThat(validated.workflow().initialStatus()).isEqualTo("DRAFT");
        assertThat(validated.workflow().transitions()).hasSize(2);
        assertThat(validated.workflow().transitions().get(1).requireRemarks()).isTrue();
        assertThat(validated.workflow().transitions().get(0).requireRemarks()).isFalse();

        ModuleBlueprint noInitial = MAPPER.treeToValue(MAPPER.readTree("""
                {
                  "moduleName": "cuti",
                  "label": "Cuti",
                  "softDelete": true,
                  "fields": [{"name": "nama", "label": "Nama", "type": "string"}],
                  "workflow": {
                    "transitions": [
                      {"action": "SUBMIT", "label": "Hantar", "from": "DRAFT", "to": "PENDING",
                       "allowedRoles": ["MAKER"]}
                    ]
                  }
                }
                """), ModuleBlueprint.class);
        assertThat(ModuleBlueprintValidator.validate(noInitial).workflow().initialStatus()).isEqualTo("DRAFT");

        ModuleBlueprint disabled = MAPPER.treeToValue(MAPPER.readTree("""
                {
                  "moduleName": "cuti",
                  "label": "Cuti",
                  "softDelete": true,
                  "fields": [{"name": "nama", "label": "Nama", "type": "string"}],
                  "workflow": {"enabled": false, "transitions": []}
                }
                """), ModuleBlueprint.class);
        assertThat(ModuleBlueprintValidator.validate(disabled).workflow()).isNull();

        ModuleBlueprint noWorkflow = new ModuleBlueprint("cuti", "Cuti", true, List.of(field("nama", "string")));
        assertThat(ModuleBlueprintValidator.validate(noWorkflow).workflow()).isNull();
    }

    @Test
    void rejectsInvalidWorkflowDefinitions() {
        assertWorkflowError("{\"enabled\": true, \"transitions\": []}", "workflow.transitions");
        assertWorkflowError("{\"initialStatus\": \"draft\", \"transitions\": [" + validTransitionJson() + "]}",
                "workflow.initialStatus");
        assertWorkflowError("{\"transitions\": [{\"action\": \"submit\", \"label\": \"Hantar\", \"from\": \"DRAFT\", \"to\": \"PENDING\", \"allowedRoles\": [\"MAKER\"]}]}",
                "workflow.transitions[0].action");
        assertWorkflowError(duplicateActionWorkflowJson(),
                "duplicate action");
        assertWorkflowError("{\"transitions\": [{\"action\": \"SUBMIT\", \"label\": \"Hantar\", \"from\": \"DRAFT\", \"to\": \"PENDING\", \"allowedRoles\": []}]}",
                "allowedRoles");
        assertWorkflowError("{\"transitions\": [{\"action\": \"SUBMIT\", \"label\": \"Hantar\", \"from\": \"DRAFT\", \"to\": \"PENDING\", \"allowedRoles\": [\"bad-role\"]}]}",
                "allowedRoles");
        assertWorkflowError("{\"transitions\": [{\"action\": \"SUBMIT\", \"label\": \"Hantar\", \"from\": \"DRAFT\", \"to\": \"DRAFT\", \"allowedRoles\": [\"MAKER\"]}]}",
                "must differ");
        assertWorkflowError("{\"transitions\": [{\"action\": \"SUBMIT\", \"label\": \"Hantar\", \"from\": \"DRAFT\", \"to\": \"PENDING\", \"allowedRoles\": [\"MAKER\", \"MAKER\"]}]}",
                "duplicate role");
    }

    @Test
    void validatesOptionalTransitionNotificationHooks() throws Exception {
        String workflow = """
                {"transitions": [
                  {"action": "SUBMIT", "label": "Hantar", "from": "DRAFT", "to": "PENDING", "allowedRoles": ["MAKER"],
                   "notifications": {"notifyRoles": ["APPROVER", "SUPER_ADMIN"], "webhookUrl": "  https://hooks.example.test/notify?token=abc  "}},
                  {"action": "APPROVE", "label": "Lulus", "from": "PENDING", "to": "APPROVED", "allowedRoles": ["APPROVER"],
                   "notifications": {"webhookUrl": "http://127.0.0.1:8081/hook"}},
                  {"action": "TOLAK", "label": "Tolak", "from": "PENDING", "to": "REJECTED", "allowedRoles": ["APPROVER"],
                   "notifications": {"notifyRoles": ["MAKER"]}}
                ]}
                """;
        String json = """
                {
                  "moduleName": "cuti",
                  "label": "Cuti",
                  "softDelete": true,
                  "fields": [{"name": "nama", "label": "Nama", "type": "string"}],
                  "workflow": %s
                }
                """.formatted(workflow);
        ValidatedModuleBlueprint validated = ModuleBlueprintValidator.validate(
                MAPPER.treeToValue(MAPPER.readTree(json), ModuleBlueprint.class));

        ValidatedTransition submit = validated.workflow().transitions().get(0);
        assertThat(submit.notifications()).isNotNull();
        assertThat(submit.notifications().notifyRoles()).containsExactly("APPROVER", "SUPER_ADMIN");
        assertThat(submit.notifications().webhookUrl())
                .isEqualTo("https://hooks.example.test/notify?token=abc");
        assertThat(submit.notifications().hasAny()).isTrue();

        ValidatedTransition approve = validated.workflow().transitions().get(1);
        assertThat(approve.notifications().notifyRoles()).isEmpty();
        assertThat(approve.notifications().webhookUrl()).isEqualTo("http://127.0.0.1:8081/hook");

        ValidatedTransition reject = validated.workflow().transitions().get(2);
        assertThat(reject.notifications().notifyRoles()).containsExactly("MAKER");
        assertThat(reject.notifications().webhookUrl()).isNull();

        // Transitions without a notifications block stay unchanged.
        String plainJson = """
                {
                  "moduleName": "cuti",
                  "label": "Cuti",
                  "softDelete": true,
                  "fields": [{"name": "nama", "label": "Nama", "type": "string"}],
                  "workflow": {"transitions": [%s]}
                }
                """.formatted(validTransitionJson());
        ValidatedModuleBlueprint plain = ModuleBlueprintValidator.validate(
                MAPPER.treeToValue(MAPPER.readTree(plainJson), ModuleBlueprint.class));
        assertThat(plain.workflow().transitions().getFirst().notifications()).isNull();

        assertNotificationError("{\"notifyRoles\": [\"bad-role\"]}", "workflow.transitions[0].notifications.notifyRoles");
        assertNotificationError("{\"notifyRoles\": [\"MAKER\", \"MAKER\"]}", "duplicate role 'MAKER'");
        assertNotificationError("{\"notifyRoles\": [\"\"]}", "workflow.transitions[0].notifications.notifyRoles");
        assertNotificationError("{}", "must configure notifyRoles or webhookUrl");
        assertNotificationError("{\"notifyRoles\": [], \"webhookUrl\": \"   \"}", "must configure notifyRoles or webhookUrl");
        assertNotificationError("{\"webhookUrl\": \"ftp://hooks.example.test/hook\"}", "http or https");
        assertNotificationError("{\"webhookUrl\": \"/relative/hook\"}", "workflow.transitions[0].notifications.webhookUrl");
        assertNotificationError("{\"webhookUrl\": \"https://\"}", "workflow.transitions[0].notifications.webhookUrl");
        assertNotificationError("{\"webhookUrl\": \"https://user:pass@hooks.example.test/hook\"}", "user information");
        assertNotificationError("{\"webhookUrl\": \"https://hooks.example.test/a b\"}", "whitespace");
        assertNotificationError("{\"webhookUrl\": \"http://hooks.example.test:99999/hook\"}",
                "workflow.transitions[0].notifications.webhookUrl");

        List<String> tooManyRoles = new ArrayList<>();
        for (int i = 0; i < ModuleBlueprintValidator.MAX_NOTIFY_ROLES + 1; i++) {
            tooManyRoles.add("ROLE_" + i);
        }
        assertNotificationError(
                "{\"notifyRoles\": [" + String.join(", ", tooManyRoles.stream().map(r -> "\"" + r + "\"").toList()) + "]}",
                "at most 20 role codes");

        String longUrl = "https://hooks.example.test/" + "a".repeat(ModuleBlueprintValidator.MAX_WEBHOOK_URL_LENGTH);
        assertNotificationError("{\"webhookUrl\": \"" + longUrl + "\"}", "at most 2048 characters");
    }

    private static void assertNotificationError(String notificationsJson, String expectedPart) {
        assertWorkflowError(
                "{\"transitions\": [{\"action\": \"SUBMIT\", \"label\": \"Hantar\", \"from\": \"DRAFT\", "
                        + "\"to\": \"PENDING\", \"allowedRoles\": [\"MAKER\"], \"notifications\": "
                        + notificationsJson + "}]}",
                expectedPart);
    }

    private static String validTransitionJson() {
        return "{\"action\": \"SUBMIT\", \"label\": \"Hantar\", \"from\": \"DRAFT\", \"to\": \"PENDING\", \"allowedRoles\": [\"MAKER\"]}";
    }

    private static String duplicateActionWorkflowJson() {
        return "{\"transitions\": [" + validTransitionJson() + ", " + validTransitionJson() + "]}";
    }

    private static void assertWorkflowError(String workflowJson, String expectedPart) {
        String json = """
                {
                  "moduleName": "cuti",
                  "label": "Cuti",
                  "softDelete": true,
                  "fields": [{"name": "nama", "label": "Nama", "type": "string"}],
                  "workflow": %s
                }
                """.formatted(workflowJson);
        BlueprintValidationException ex = invalid(
                MAPPER.treeToValue(MAPPER.readTree(json), ModuleBlueprint.class));
        assertThat(ex.errors()).anyMatch(error -> error.contains(expectedPart));
    }

    @Test
    void acceptsAllTypesNormalizesDefaultsAndAllowsObjectOptions() throws Exception {
        String json = """
                {
                  "moduleName": "semua_tipe",
                  "label": "Semua Tipe",
                  "softDelete": true,
                  "fields": [
                    {"name": "teks", "label": "Teks", "type": "string", "maxLength": 20, "defaultValue": "O'Reilly"},
                    {"name": "catatan", "label": "Catatan", "type": "text", "maxLength": 50, "defaultValue": "Halo"},
                    {"name": "angka", "label": "Angka", "type": "integer", "defaultValue": -7},
                    {"name": "desimal", "label": "Desimal", "type": "decimal", "defaultValue": 0.00},
                    {"name": "desimal_teks", "label": "Desimal Teks", "type": "decimal", "defaultValue": "12.50"},
                    {"name": "centang", "label": "Centang", "type": "boolean", "defaultValue": true},
                    {"name": "tanggal", "label": "Tanggal", "type": "date", "defaultValue": "2026-12-16"},
                    {"name": "waktu", "label": "Waktu", "type": "datetime", "defaultValue": "2026-12-16T08:00:00+07:00"},
                    {"name": "waktu_lokal", "label": "Waktu Lokal", "type": "datetime", "defaultValue": "2026-12-16 08:00:00"},
                    {"name": "data", "label": "Data", "type": "jsonb", "defaultValue": {"a": [1, 2], "b": null}},
                    {"name": "status", "label": "Status", "type": "string", "defaultValue": "draft",
                     "options": ["draft", {"value": "final", "label": "Final"}]},
                    {"name": "induk_id", "label": "Induk", "type": "relation", "relationModule": "semua_tipe"}
                  ]
                }
                """;
        ModuleBlueprint blueprint = MAPPER.treeToValue(MAPPER.readTree(json), ModuleBlueprint.class);

        ValidatedModuleBlueprint validated = ModuleBlueprintValidator.validate(blueprint);

        assertThat(validated.fields()).hasSize(12);
        ValidatedField teks = field(validated, "teks");
        assertThat(teks.defaultValue().stringValue()).isEqualTo("O'Reilly");
        assertThat(teks.maxLength()).isEqualTo(20);

        ValidatedField angka = field(validated, "angka");
        assertThat(angka.defaultValue().intValue()).isEqualTo(-7);

        ValidatedField desimal = field(validated, "desimal");
        assertThat(desimal.defaultValue().decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);
        ValidatedField desimalTeks = field(validated, "desimal_teks");
        assertThat(desimalTeks.defaultValue().decimalValue()).isEqualByComparingTo(new BigDecimal("12.5"));

        ValidatedField waktu = field(validated, "waktu");
        assertThat(waktu.defaultValue().stringValue()).isEqualTo("2026-12-16T01:00:00Z");
        ValidatedField waktuLokal = field(validated, "waktu_lokal");
        assertThat(waktuLokal.defaultValue().stringValue()).isEqualTo("2026-12-16T08:00:00Z");

        JsonNode data = field(validated, "data").defaultValue();
        assertThat(data.get("a").size()).isEqualTo(2);
        assertThat(data.get("b").isNull()).isTrue();

        ValidatedField status = field(validated, "status");
        assertThat(status.options()).hasSize(2);
        assertThat(status.options().get(1).get("value").stringValue()).isEqualTo("final");
        assertThat(status.defaultValue().stringValue()).isEqualTo("draft");

        ValidatedField relation = field(validated, "induk_id");
        assertThat(relation.relationModule()).isEqualTo("semua_tipe");
        assertThat(relation.options().isEmpty()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Vendor", "vendor-lokal", "1vendor", "v", "vendor;drop table x",
            "_vendor", "vendor name", "vendor' OR 1=1--", ""
    })
    void rejectsUnsafeModuleNames(String moduleName) {
        ModuleBlueprint blueprint = new ModuleBlueprint(
                moduleName, "Vendor", true, List.of(field("nama", "string")));

        BlueprintValidationException ex = invalid(blueprint);

        assertThat(ex.errors()).anyMatch(error -> error.startsWith("moduleName"));
    }

    @Test
    void moduleNameLimitKeepsPrefixedTableInsideStrictIdentifierLimit() {
        String longestValid = "a".repeat(47);
        ValidatedModuleBlueprint valid = ModuleBlueprintValidator.validate(new ModuleBlueprint(
                longestValid, "Vendor", true, List.of(field("nama", "string"))));
        assertThat(valid.tableName()).isEqualTo("app_" + longestValid);
        assertThat(valid.tableName()).hasSize(51);
        assertThat(ModuleBlueprintValidator.IDENTIFIER_PATTERN.matcher(valid.tableName()).matches()).isTrue();

        BlueprintValidationException ex = invalid(new ModuleBlueprint(
                "a".repeat(48), "Vendor", true, List.of(field("nama", "string"))));
        assertThat(ex.errors()).anyMatch(error -> error.contains("at most 47"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Nama", "1nama", "n", "nama;drop table x", "nama vendor",
            "id", "created_at", "updated_at", "deleted_at", "workflow_status", "workflow_remarks", "ctid", "xmin"
    })
    void rejectsUnsafeOrReservedFieldNames(String fieldName) {
        ModuleBlueprint blueprint = new ModuleBlueprint(
                "vendor", "Vendor", true, List.of(field(fieldName, "string")));

        BlueprintValidationException ex = invalid(blueprint);

        assertThat(ex.errors()).anyMatch(error -> error.startsWith("fields[0].name:"));
    }

    @Test
    void rejectsDuplicateFieldsEmptyFieldsAndMissingSoftDelete() {
        ModuleBlueprint duplicate = new ModuleBlueprint("vendor", "Vendor", true, List.of(
                field("nama", "string"), field("nama", "text")));
        assertThat(invalid(duplicate).errors())
                .anyMatch(error -> error.contains("duplicate field name 'nama'"));

        BlueprintValidationException empty = invalid(new ModuleBlueprint("vendor", "Vendor", true, List.of()));
        assertThat(empty.errors()).anyMatch(error -> error.contains("at least one field"));

        BlueprintValidationException noSoftDelete = invalid(
                new ModuleBlueprint("vendor", "   ", null, List.of(field("nama", "string"))));
        assertThat(noSoftDelete.errors())
                .anyMatch(error -> error.contains("softDelete is required"))
                .anyMatch(error -> error.contains("label is required"));
    }

    @Test
    void rejectsInvalidTypesAndTypeSpecificProperties() {
        assertError(field("status", "money"), "must be one of");
        assertError(new FieldBlueprint("umur", "Umur", "integer", null, null, null, 10, null, null, null),
                "maxLength: only allowed for string and text");
        assertError(new FieldBlueprint("nama", "Nama", "string", null, null, null, 0, null, null, null),
                "maxLength: must be between 1 and 10000");
        assertError(new FieldBlueprint("nama", "Nama", "string", null, null, null, 10_001, null, null, null),
                "maxLength: must be between 1 and 10000");
        assertError(new FieldBlueprint("status", "Status", "string", null, null, null, null,
                        MAPPER.readTree("{\"value\":\"draft\"}"), null, null),
                "options: must be a JSON array");
        assertError(new FieldBlueprint("data", "Data", "jsonb", null, true, null, null, null, null, null),
                "unique: not supported for jsonb");

        assertError(new FieldBlueprint("vendor_id", "Vendor", "relation", null, null, null, null, null, null, null),
                "relationModule: is required");
        assertError(new FieldBlueprint("vendor_id", "Vendor", "relation", null, null, null, null, null, "Bad-Name", null),
                "relationModule: moduleName must match");
        assertError(new FieldBlueprint("vendor_id", "Vendor", "relation", null, null,
                        MAPPER.readTree("1"), null, null, "vendor", null),
                "defaultValue: not allowed for relation");
        assertError(new FieldBlueprint("vendor_id", "Vendor", "relation", null, null, null, null,
                        MAPPER.readTree("[\"a\"]"), "vendor", null),
                "options: not allowed for relation");
        assertError(new FieldBlueprint("vendor_id", "Vendor", "relation", null, null, null, 5, null, "vendor", null),
                "maxLength: only allowed for string and text");
        assertError(new FieldBlueprint("nama", "Nama", "string", null, null, null, null, null, "vendor", null),
                "relationModule: only allowed when type is relation");
        assertError(new FieldBlueprint("nama", "Nama", "string", null, null,
                        MAPPER.readTree("\"abcd\""), 3, null, null, null),
                "defaultValue: must be at most 3 characters");
    }

    @Test
    void acceptsAndValidatesRelationDisplayFieldAndFileTypes() {
        ModuleBlueprint raw = new ModuleBlueprint(
                "dokumen",
                "Dokumen",
                true,
                List.of(
                        new FieldBlueprint("judul", "Judul", "string", null, null, null, null, null, null, null),
                        new FieldBlueprint("vendor_id", "Vendor", "relation", null, null, null, null, null,
                                "vendor", "nama_vendor"),
                        new FieldBlueprint("berkas", "Berkas", "file", null, null, null, null, null, null, null),
                        new FieldBlueprint("foto", "Foto", "image", null, true, null, null, null, null, null)));

        ValidatedModuleBlueprint validated = ModuleBlueprintValidator.validate(raw);

        assertThat(field(validated, "vendor_id").relationDisplayField()).isEqualTo("nama_vendor");
        assertThat(field(validated, "judul").relationDisplayField()).isNull();
        assertThat(field(validated, "berkas").type()).isEqualTo(FieldType.FILE);
        assertThat(field(validated, "foto").type()).isEqualTo(FieldType.IMAGE);
        assertThat(field(validated, "foto").unique()).isTrue();

        assertError(new FieldBlueprint("vendor_id", "Vendor", "relation", null, null, null, null, null,
                        "vendor", "Bad-Name"),
                "relationDisplayField: must match");
        assertError(new FieldBlueprint("judul", "Judul", "string", null, null, null, null, null, null, "nama"),
                "relationDisplayField: only allowed when type is relation");
        assertError(new FieldBlueprint("berkas", "Berkas", "file", null, null,
                        MAPPER.readTree("\"/api/files/x\""), null, null, null, null),
                "defaultValue: not allowed for file");
        assertError(new FieldBlueprint("foto", "Foto", "image", null, null, null, null,
                        MAPPER.readTree("[\"a\"]"), null, null),
                "options: not allowed for image");
    }

    @Test
    void rejectsInvalidTypedDefaults() {
        String json = """
                {
                  "moduleName": "vendor",
                  "label": "Vendor",
                  "softDelete": true,
                  "fields": [
                    {"name": "satu", "label": "Satu", "type": "integer", "defaultValue": 1.5},
                    {"name": "dua", "label": "Dua", "type": "integer", "defaultValue": "10"},
                    {"name": "tiga", "label": "Tiga", "type": "decimal", "defaultValue": "abc"},
                    {"name": "empat", "label": "Empat", "type": "boolean", "defaultValue": "true"},
                    {"name": "lima", "label": "Lima", "type": "date", "defaultValue": "16-12-2026"},
                    {"name": "enam", "label": "Enam", "type": "datetime", "defaultValue": "not-a-date"},
                    {"name": "tujuh", "label": "Tujuh", "type": "string", "defaultValue": 123},
                    {"name": "delapan", "label": "Delapan", "type": "text", "defaultValue": 123},
                    {"name": "sembilan", "label": "Sembilan", "type": "integer", "defaultValue": 2147483648},
                    {"name": "sepuluh", "label": "Sepuluh", "type": "jsonb", "defaultValue": {"x": "a\\u0000b"}}
                  ]
                }
                """;
        BlueprintValidationException ex = invalid(MAPPER.treeToValue(MAPPER.readTree(json), ModuleBlueprint.class));

        assertThat(ex.errors()).hasSize(10);
        assertThat(ex.errors()).anyMatch(error -> error.startsWith("fields[0].defaultValue:") && error.contains("integer"));
        assertThat(ex.errors()).anyMatch(error -> error.startsWith("fields[2].defaultValue:") && error.contains("decimal"));
        assertThat(ex.errors()).anyMatch(error -> error.startsWith("fields[4].defaultValue:") && error.contains("date"));
        assertThat(ex.errors()).anyMatch(error -> error.startsWith("fields[5].defaultValue:") && error.contains("datetime"));
        assertThat(ex.errors()).anyMatch(error -> error.startsWith("fields[8].defaultValue:") && error.contains("integer"));
        assertThat(ex.errors()).anyMatch(error -> error.startsWith("fields[9].defaultValue:") && error.contains("NUL"));
    }

    @Test
    void requireModuleNameUsesTheSameIdentifierRules() {
        assertThat(ModuleBlueprintValidator.requireModuleName("vendor_lokal")).isEqualTo("vendor_lokal");
        BlueprintValidationException ex = invalidModuleName("Vendor;DROP");
        assertThat(ex.errors()).anyMatch(error -> error.contains("moduleName must match"));
    }

    private static BlueprintValidationException invalidModuleName(String moduleName) {
        try {
            ModuleBlueprintValidator.requireModuleName(moduleName);
            return fail("Expected BlueprintValidationException for " + moduleName);
        } catch (BlueprintValidationException ex) {
            return ex;
        }
    }

    private static void assertError(FieldBlueprint field, String expectedMessagePart) {
        BlueprintValidationException ex = invalid(new ModuleBlueprint(
                "vendor", "Vendor", true, List.of(field)));
        assertThat(ex.errors()).anyMatch(error -> error.contains(expectedMessagePart));
    }

    private static ValidatedField field(ValidatedModuleBlueprint blueprint, String name) {
        return blueprint.fields().stream()
                .filter(field -> field.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static FieldBlueprint field(String name, String type) {
        return new FieldBlueprint(name, "Label " + name, type, null, null, null, null, null, null, null);
    }

    private static BlueprintValidationException invalid(ModuleBlueprint blueprint) {
        try {
            ModuleBlueprintValidator.validate(blueprint);
            return fail("Expected BlueprintValidationException");
        } catch (BlueprintValidationException ex) {
            return ex;
        }
    }
}
