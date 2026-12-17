package io.nocode.framework.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class DynamicDdlServiceTest {

    @Test
    void generatedNamesStayWithinTheStrictIdentifierLimitAndAreDeterministic() {
        String shortName = DynamicDdlService.generatedName("uq_app_vendor_nomor");
        assertThat(shortName).isEqualTo("uq_app_vendor_nomor");

        String table = "app_" + "m".repeat(47);
        String column = "f".repeat(51);
        String raw = "ix_" + table + "_" + column + "_gin";
        String generated = DynamicDdlService.generatedName(raw);

        assertThat(generated).hasSize(51);
        assertThat(generated).matches(ModuleBlueprintValidator.IDENTIFIER_REGEX);
        assertThat(generated).startsWith(raw.substring(0, 42));
        assertThat(DynamicDdlService.generatedName(raw)).isEqualTo(generated);
        assertThat(DynamicDdlService.generatedName(raw + "2")).isNotEqualTo(generated);
    }

    @Test
    void tableAndColumnQuotingRejectsUnsafeAndReservedIdentifiers() {
        assertThat(DynamicDdlService.quoteTable("app_permohonan_vendor")).isEqualTo("\"app_permohonan_vendor\"");
        assertThat(DynamicDdlService.quoteColumn("nama_vendor")).isEqualTo("\"nama_vendor\"");

        for (String unsafeTable : new String[]{
                "vendor", "app_Vendor", "app_vendor;drop table x", "app_vendor\"", "app_", "app_v"
        }) {
            assertThatThrownBy(() -> DynamicDdlService.quoteTable(unsafeTable))
                    .as("table %s", unsafeTable)
                    .isInstanceOf(IllegalArgumentException.class);
        }

        for (String unsafeColumn : new String[]{
                "id", "created_at", "updated_at", "deleted_at", "updated_at",
                "nama;drop table x", "Nama", "x", "nama_vendor\""
        }) {
            assertThatThrownBy(() -> DynamicDdlService.quoteColumn(unsafeColumn))
                    .as("column %s", unsafeColumn)
                    .isInstanceOf(IllegalArgumentException.class);
        }

        assertThatThrownBy(() -> DynamicDdlService.quoteIdentifier("ix_app_vendor_bad-name"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
