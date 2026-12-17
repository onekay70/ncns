package io.nocode.framework.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.nocode.framework.ai.AiBlueprintGenerator.Generation;
import io.nocode.framework.metadata.ModuleBlueprint;
import io.nocode.framework.metadata.ModuleBlueprint.FieldBlueprint;
import java.util.List;
import org.junit.jupiter.api.Test;

class AiBlueprintGeneratorTest {

    private final AiBlueprintGenerator generator = new AiBlueprintGenerator();

    @Test
    void generatesEnglishVendorBlueprintWithDetectedFields() {
        Generation generation = generator.generate(
                "Build a vendor management app to track name, email, phone, address, category and active status");

        ModuleBlueprint blueprint = generation.blueprint();
        assertThat(generation.simulated()).isTrue();
        assertThat(blueprint.moduleName()).isEqualTo("pembekal");
        assertThat(blueprint.label()).isEqualTo("Vendor");
        assertThat(blueprint.softDelete()).isTrue();
        assertThat(blueprint.fields()).extracting(FieldBlueprint::name)
                .contains("code", "name", "email", "phone", "address", "category", "active", "status");
        assertThat(field(blueprint, "code").unique()).isTrue();
        assertThat(field(blueprint, "code").required()).isTrue();
        assertThat(field(blueprint, "name").maxLength()).isEqualTo(120);
        assertThat(field(blueprint, "email").type()).isEqualTo("string");
        assertThat(field(blueprint, "email").unique()).isTrue();
        assertThat(field(blueprint, "address").type()).isEqualTo("text");
        assertThat(field(blueprint, "active").type()).isEqualTo("boolean");
        assertThat(field(blueprint, "active").defaultValue().booleanValue()).isTrue();
        assertThat(field(blueprint, "status").type()).isEqualTo("string");
        assertThat(field(blueprint, "status").defaultValue().stringValue()).isEqualTo("draft");
        assertThat(field(blueprint, "status").options().size()).isEqualTo(4);
    }

    @Test
    void generatesMalayInventoryBlueprintWithMalayFieldNamesAndLabels() {
        Generation generation = generator.generate(
                "Saya ingin buat aplikasi inventori untuk simpan rekod stok dengan nama barang, harga, "
                        + "kuantiti, kategori, lampiran dan tarikh luput");

        ModuleBlueprint blueprint = generation.blueprint();
        assertThat(blueprint.moduleName()).isEqualTo("inventori");
        assertThat(blueprint.label()).isEqualTo("Inventori");
        assertThat(generation.summary()).contains("Bahasa Melayu detected");
        assertThat(blueprint.fields()).extracting(FieldBlueprint::name)
                .contains("kod", "nama", "harga", "kuantiti", "kategori", "lampiran", "tarikh_tamat", "status");
        assertThat(field(blueprint, "nama").label()).isEqualTo("Nama");
        assertThat(field(blueprint, "harga").type()).isEqualTo("decimal");
        assertThat(field(blueprint, "kuantiti").type()).isEqualTo("integer");
        assertThat(field(blueprint, "kuantiti").defaultValue().intValue()).isZero();
        assertThat(field(blueprint, "lampiran").type()).isEqualTo("jsonb");
        assertThat(field(blueprint, "tarikh_tamat").type()).isEqualTo("date");
        assertThat(field(blueprint, "status").defaultValue().stringValue()).isEqualTo("draf");
        assertThat(field(blueprint, "status").options().toString()).contains("diluluskan");
        assertThat(field(blueprint, "status").options().toString()).doesNotContain("approved");
    }

    @Test
    void recognisesPermohonanVendorBeforeGenericVendorOrApplication() {
        Generation generation = generator.generate(
                "A vendor registration app with status and a deadline date");

        assertThat(generation.blueprint().moduleName()).isEqualTo("permohonan_vendor");
        assertThat(generation.blueprint().label()).isEqualTo("Vendor Application");
        assertThat(generation.blueprint().fields()).extracting(FieldBlueprint::name)
                .contains("code", "name", "status", "end_date");
    }

    @Test
    void readsExplicitFieldListsAndInfersTypes() {
        Generation generation = generator.generate(
                "Create a booking app with fields: room name, start date, end date, amount, notes, email");

        ModuleBlueprint blueprint = generation.blueprint();
        assertThat(blueprint.moduleName()).isEqualTo("tempahan");
        assertThat(blueprint.fields()).extracting(FieldBlueprint::name)
                .contains("room_name", "start_date", "end_date", "amount", "notes", "email");
        assertThat(field(blueprint, "room_name").type()).isEqualTo("string");
        assertThat(field(blueprint, "start_date").type()).isEqualTo("date");
        assertThat(field(blueprint, "amount").type()).isEqualTo("decimal");
        assertThat(field(blueprint, "notes").type()).isEqualTo("text");
    }

    @Test
    void fallsBackToSanitisedWordsFromThePrompt() {
        Generation generation = generator.generate("simple library membership tracker");

        ModuleBlueprint blueprint = generation.blueprint();
        assertThat(blueprint.moduleName()).matches("^[a-z][a-z0-9_]{1,47}$");
        assertThat(blueprint.label()).isNotBlank();
        assertThat(blueprint.fields()).extracting(FieldBlueprint::name).contains("code", "name");
    }

    @Test
    void rejectsBlankOversizedAndMissingPrompts() {
        assertThatThrownBy(() -> generator.generate(null))
                .isInstanceOf(AiPromptException.class)
                .hasMessageContaining("prompt is required");
        assertThatThrownBy(() -> generator.generate("   "))
                .isInstanceOf(AiPromptException.class);
        assertThatThrownBy(() -> generator.generate("a".repeat(AiBlueprintGenerator.MAX_PROMPT_LENGTH + 1)))
                .isInstanceOf(AiPromptException.class)
                .hasMessageContaining("at most");
    }

    private static FieldBlueprint field(ModuleBlueprint blueprint, String name) {
        List<FieldBlueprint> matches = blueprint.fields().stream()
                .filter(field -> field.name().equals(name))
                .toList();
        assertThat(matches).as("field %s", name).hasSize(1);
        return matches.getFirst();
    }
}
