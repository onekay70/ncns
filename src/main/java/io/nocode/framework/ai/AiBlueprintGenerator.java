package io.nocode.framework.ai;

import io.nocode.framework.metadata.ModuleBlueprint;
import io.nocode.framework.metadata.ModuleBlueprint.FieldBlueprint;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Local, rule-based draft blueprint generator for the "AI App Generator" dialog.
 *
 * <p>This is intentionally a deterministic keyword extractor rather than a call to a
 * large language model. It recognises common English and Bahasa Melayu app descriptions,
 * chooses a module name, and assembles a valid blueprint that can be reviewed in App
 * Studio before deployment. Responses are marked {@code simulated: true}.
 */
@Service
public class AiBlueprintGenerator {

    public static final int MAX_PROMPT_LENGTH = 2000;

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private static final int MAX_FIELDS = 200;

    private static final int MAX_MODULE_NAME_LENGTH = 47;

    private static final Pattern SNAKE_CLEAN = Pattern.compile("[^a-z0-9]+");

    private static final Pattern IDENTIFIER = Pattern.compile("^[a-z][a-z0-9_]{1,47}$");

    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "to", "for", "of", "and", "with", "that", "this", "app", "application",
            "system", "simple", "small", "new", "my", "our", "please", "create", "build", "make",
            "saya", "ingin", "mahu", "nak", "untuk", "dengan", "dan", "yang", "di", "ke", "bagi",
            "aplikasi", "sistem", "senarai", "sebuah", "satu", "membuat", "bina", "boleh", "ini", "itu");

    private static final Set<String> MALAY_WORDS = Set.of(
            "saya", "ingin", "mahu", "aplikasi", "untuk", "dengan", "dan", "senarai", "nama", "tarikh",
            "stok", "harga", "pelanggan", "pembekal", "pekerja", "permohonan", "tempahan", "invois",
            "bayaran", "simpan", "rekod", "medan", "butiran", "aktif", "jumlah", "bilangan", "kategori",
            "catatan", "keterangan", "alamat", "telefon", "emel", "masa", "cuti", "tugas", "projek",
            "aset", "dokumen", "lampiran", "keutamaan", "kod", "rujukan", "produk", "pesanan",
            "perbelanjaan", "pelajar", "kursus", "aduan", "tiket", "penilaian", "tidak", "dalaman", "bagi");

    /** Domain keyword table, checked in order. First match wins. */
    private static final List<Domain> DOMAINS = List.of(
            new Domain("permohonan_vendor", "Vendor Application", "Permohonan Vendor",
                    "permohonan vendor", "vendor application", "vendor registration",
                    "pendaftaran vendor", "register vendor"),
            new Domain("pembekal", "Vendor", "Pembekal", "vendor", "supplier", "pembekal"),
            new Domain("pelanggan", "Customer", "Pelanggan", "customer", "client", "pelanggan"),
            new Domain("inventori", "Inventory", "Inventori",
                    "inventory", "inventori", "stock", "stok", "warehouse", "gudang"),
            new Domain("produk", "Product", "Produk", "product", "produk", "barang", "catalog", "katalog"),
            new Domain("pesanan", "Order", "Pesanan", "order", "pesanan", "purchase order"),
            new Domain("invois", "Invoice", "Invois", "invoice", "invois", "bil"),
            new Domain("bayaran", "Payment", "Bayaran", "payment", "bayaran", "pembayaran"),
            new Domain("pekerja", "Employee", "Pekerja",
                    "employee", "staff", "pekerja", "staf", "human resource", "hr"),
            new Domain("cuti", "Leave Request", "Permohonan Cuti",
                    "leave request", "leave application", "permohonan cuti", "cuti"),
            new Domain("projek", "Project", "Projek", "project", "projek"),
            new Domain("tugas", "Task", "Tugas", "task", "tugas", "to-do", "todo"),
            new Domain("tiket", "Ticket", "Tiket",
                    "ticket", "tiket", "helpdesk", "aduan", "complaint", "support"),
            new Domain("aset", "Asset", "Aset", "asset", "aset", "equipment", "peralatan"),
            new Domain("tempahan", "Booking", "Tempahan",
                    "booking", "tempahan", "reservation", "room", "bilik", "facility", "fasiliti"),
            new Domain("pelajar", "Student", "Pelajar", "student", "pelajar", "murid"),
            new Domain("kursus", "Course", "Kursus", "course", "kursus", "training", "latihan"),
            new Domain("acara", "Event", "Acara", "event", "acara", "seminar", "program"),
            new Domain("dokumen", "Document", "Dokumen", "document", "dokumen", "file registry"),
            new Domain("perbelanjaan", "Expense", "Perbelanjaan",
                    "expense", "perbelanjaan", "claim", "tuntutan"),
            new Domain("permohonan", "Application", "Permohonan",
                    "application", "permohonan", "request", "permintaan"));

    /** Domains that usually carry a workflow status column. */
    private static final Set<String> STATUS_DOMAINS = Set.of(
            "permohonan_vendor", "permohonan", "pesanan", "invois", "cuti", "tiket", "tempahan",
            "projek", "tugas", "perbelanjaan", "bayaran", "inventori", "aset");

    /** Validates and trims a generation prompt; shared by the local and model-backed paths. */
    public static String normalizePrompt(String rawPrompt) {
        if (rawPrompt == null || rawPrompt.isBlank()) {
            throw new AiPromptException("prompt is required: describe the app you want to create");
        }
        String prompt = rawPrompt.trim();
        if (prompt.length() > MAX_PROMPT_LENGTH) {
            throw new AiPromptException("prompt must be at most " + MAX_PROMPT_LENGTH + " characters");
        }
        return prompt;
    }

    /** Generates a draft blueprint from a plain English or Bahasa Melayu description. */
    public Generation generate(String rawPrompt) {
        String prompt = normalizePrompt(rawPrompt);
        String lower = prompt.toLowerCase(Locale.ROOT);
        boolean malay = isMalay(lower);

        Domain domain = detectDomain(lower);
        String moduleName;
        String label;
        if (domain != null) {
            moduleName = domain.moduleName();
            label = malay ? domain.labelMs() : domain.labelEn();
        } else {
            String fallback = fallbackModuleName(lower);
            moduleName = fallback;
            label = titleCase(fallback.replace('_', ' '));
        }

        List<FieldBlueprint> fields = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();

        add(fields, names, field(malay ? "kod" : "code", malay ? "Kod" : "Code",
                "string", true, true, null, 40, null, null));
        add(fields, names, field(malay ? "nama" : "name", malay ? "Nama" : "Name",
                "string", true, false, null, 120, null, null));

        if (mentions(lower, "email", "emel", "e-mel")) {
            add(fields, names, field(malay ? "emel" : "email", malay ? "Emel" : "Email",
                    "string", false, true, null, 120, null, null));
        }
        if (mentions(lower, "phone", "telefon", "no telefon", "nombor telefon", "phone number", "hp")) {
            add(fields, names, field(malay ? "telefon" : "phone", malay ? "Telefon" : "Phone",
                    "string", false, false, null, 30, null, null));
        }
        if (mentions(lower, "address", "alamat", "lokasi", "location")) {
            add(fields, names, field(malay ? "alamat" : "address", malay ? "Alamat" : "Address",
                    "text", false, false, null, 300, null, null));
        }
        if (mentions(lower, "category", "kategori", "jenis", "type", "taip", "kumpulan", "group")) {
            add(fields, names, field(malay ? "kategori" : "category", malay ? "Kategori" : "Category",
                    "string", false, false, null, 60, null, null));
        }
        if (mentions(lower, "price", "harga")) {
            add(fields, names, field(malay ? "harga" : "price", malay ? "Harga" : "Price",
                    "decimal", false, false, null, null, null, null));
        } else if (mentions(lower, "amount", "jumlah", "nilai", "cost", "kos", "salary", "gaji",
                "budget", "bajet", "total", "fee", "yuran", "bayaran", "payment")) {
            add(fields, names, field(malay ? "jumlah" : "amount", malay ? "Jumlah" : "Amount",
                    "decimal", false, false, null, null, null, null));
        }
        if (mentions(lower, "quantity", "kuantiti", "stock", "stok", "bilangan", "unit", "units")) {
            add(fields, names, field(malay ? "kuantiti" : "quantity", malay ? "Kuantiti" : "Quantity",
                    "integer", false, false, NODES.numberNode(0), null, null, null));
        }
        if (mentions(lower, "start date", "tarikh mula", "tarikh mulai")) {
            add(fields, names, field(malay ? "tarikh_mula" : "start_date", malay ? "Tarikh Mula" : "Start Date",
                    "date", false, false, null, null, null, null));
        }
        if (mentions(lower, "deadline", "due date", "tarikh akhir", "tarikh tamat", "end date",
                "tarikh luput", "expiry", "expired", "expires")) {
            add(fields, names, field(malay ? "tarikh_tamat" : "end_date", malay ? "Tarikh Tamat" : "End Date",
                    "date", false, false, null, null, null, null));
        }
        if (mentions(lower, "tarikh", "date") && names.stream().noneMatch(name -> name.contains("tarikh") || name.endsWith("date"))) {
            add(fields, names, field(malay ? "tarikh" : "date", malay ? "Tarikh" : "Date",
                    "date", false, false, null, null, null, null));
        }
        if (mentions(lower, "masa", "waktu", "time", "timestamp", "datetime")) {
            add(fields, names, field(malay ? "masa" : "time", malay ? "Masa" : "Time",
                    "datetime", false, false, null, null, null, null));
        }
        if (mentions(lower, "priority", "prioriti", "keutamaan")) {
            String defaultValue = malay ? "sederhana" : "medium";
            List<String> options = malay
                    ? List.of("rendah", "sederhana", "tinggi")
                    : List.of("low", "medium", "high");
            add(fields, names, field(malay ? "prioriti" : "priority", malay ? "Prioriti" : "Priority",
                    "string", false, false, NODES.stringNode(defaultValue), 20,
                    stringArray(options), null));
        }
        if (mentions(lower, "description", "keterangan", "huraian", "deskripsi")) {
            add(fields, names, field(malay ? "keterangan" : "description",
                    malay ? "Keterangan" : "Description",
                    "text", false, false, null, 2000, null, null));
        }
        if (mentions(lower, "notes", "catatan", "nota", "remarks", "ulasan")) {
            add(fields, names, field(malay ? "catatan" : "notes", malay ? "Catatan" : "Notes",
                    "text", false, false, null, 1000, null, null));
        }
        if (mentions(lower, "active", "aktif")) {
            add(fields, names, field(malay ? "aktif" : "active", malay ? "Aktif" : "Active",
                    "boolean", false, false, NODES.booleanNode(true), null, null, null));
        }
        boolean statusDomain = domain != null && STATUS_DOMAINS.contains(domain.moduleName());
        if (mentions(lower, "status", "keadaan") || statusDomain) {
            String defaultValue = malay ? "draf" : "draft";
            List<String> options = malay
                    ? List.of("draf", "semakan", "diluluskan", "ditolak")
                    : List.of("draft", "review", "approved", "rejected");
            if (names.stream().noneMatch("status"::equals)) {
                add(fields, names, field("status", malay ? "Status" : "Status",
                        "string", false, false, NODES.stringNode(defaultValue), 20,
                        stringArray(options), null));
            }
        }
        if (mentions(lower, "attachment", "lampiran", "dokumen", "document", "fail", "file")) {
            add(fields, names, field(malay ? "lampiran" : "attachment",
                    malay ? "Lampiran" : "Attachment",
                    "jsonb", false, false, emptyJsonb(), null, null, null));
        }

        for (FieldBlueprint extra : explicitFields(lower, malay)) {
            if (fields.size() >= MAX_FIELDS) {
                break;
            }
            add(fields, names, extra);
        }

        ModuleBlueprint blueprint = new ModuleBlueprint(moduleName, label, true, List.copyOf(fields), null);
        String summary = "Draft blueprint '" + moduleName + "' with " + fields.size()
                + " field(s), generated locally from keywords"
                + (malay ? " (Bahasa Melayu detected)" : " (English detected)")
                + ". Review it in App Studio before deploying.";
        return new Generation(blueprint, summary, true);
    }

    private static boolean isMalay(String lower) {
        int hits = 0;
        for (String word : lower.split("[^a-z]+")) {
            if (!word.isEmpty() && MALAY_WORDS.contains(word)) {
                hits++;
            }
        }
        return hits >= 2 || lower.contains("saya") || lower.contains("aplikasi") || lower.contains("untuk");
    }

    private static Domain detectDomain(String lower) {
        for (Domain domain : DOMAINS) {
            for (String keyword : domain.keywords()) {
                if (containsPhrase(lower, keyword)) {
                    return domain;
                }
            }
        }
        return null;
    }

    private static String fallbackModuleName(String lower) {
        List<String> words = new ArrayList<>();
        for (String word : lower.split("[^a-z0-9]+")) {
            if (word.isBlank() || STOP_WORDS.contains(word)) {
                continue;
            }
            words.add(word);
            if (words.size() == 2) {
                break;
            }
        }
        String joined = String.join("_", words);
        String name = SNAKE_CLEAN.matcher(joined.toLowerCase(Locale.ROOT)).replaceAll("_")
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
        if (name.isEmpty()) {
            name = "new_module";
        }
        if (!Character.isLetter(name.charAt(0))) {
            name = "m" + name;
        }
        if (name.length() < 2) {
            name = name + "_app";
        }
        if (name.length() > MAX_MODULE_NAME_LENGTH) {
            name = name.substring(0, MAX_MODULE_NAME_LENGTH).replaceAll("_+$", "");
        }
        return IDENTIFIER.matcher(name).matches() ? name : "new_module";
    }

    /**
     * Reads an explicit "fields: name, email, phone" style list so users can name their own
     * columns even when no keyword rule recognises them.
     */
    private static List<FieldBlueprint> explicitFields(String lower, boolean malay) {
        Matcher matcher = Pattern.compile(
                "(?:with\\s+fields?|dengan\\s+(?:medan|fields?)|(?:fields?|medan|columns?)\\s*[:\\-])\\s*(.+)$")
                .matcher(lower);
        if (!matcher.find()) {
            return List.of();
        }
        String listText = matcher.group(1);
        if (listText.length() > 400) {
            listText = listText.substring(0, 400);
        }
        List<FieldBlueprint> extras = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String[] parts = listText.split("[,;]|\\band\\b|\\bdan\\b");
        for (String part : parts) {
            String cleaned = part.replaceAll("[^a-z0-9\\s_]", " ").replaceAll("\\s+", " ").trim();
            if (cleaned.isEmpty()) {
                continue;
            }
            List<String> words = new ArrayList<>();
            for (String word : cleaned.split(" ")) {
                if (!word.isBlank() && !STOP_WORDS.contains(word) && !Set.of("field", "medan", "column").contains(word)) {
                    words.add(word);
                }
                if (words.size() == 4) {
                    break;
                }
            }
            if (words.isEmpty()) {
                continue;
            }
            String name = String.join("_", words);
            if (name.length() > 51) {
                name = name.substring(0, 51).replaceAll("_+$", "");
            }
            if (!IDENTIFIER.matcher(name).matches() || !seen.add(name)) {
                continue;
            }
            String label = titleCase(String.join(" ", words));
            if (label.length() > 160) {
                label = label.substring(0, 160);
            }
            if (containsAny(name, "email", "emel")) {
                extras.add(field(name, label, "string", false, true, null, 120, null, null));
            } else if (containsAny(name, "price", "harga", "amount", "jumlah", "nilai", "cost", "kos")) {
                extras.add(field(name, label, "decimal", false, false, null, null, null, null));
            } else if (containsAny(name, "quantity", "kuantiti", "stock", "stok", "bilangan", "count")) {
                extras.add(field(name, label, "integer", false, false, NODES.numberNode(0), null, null, null));
            } else if (containsAny(name, "date", "tarikh")) {
                extras.add(field(name, label, "date", false, false, null, null, null, null));
            } else if (containsAny(name, "active", "aktif")) {
                extras.add(field(name, label, "boolean", false, false, NODES.booleanNode(true), null, null, null));
            } else if (containsAny(name, "notes", "catatan", "description", "keterangan", "address", "alamat")) {
                extras.add(field(name, label, "text", false, false, null, 1000, null, null));
            } else if (containsAny(name, "attachment", "lampiran", "document", "dokumen")) {
                extras.add(field(name, label, "jsonb", false, false, emptyJsonb(), null, null, null));
            } else {
                extras.add(field(name, label, "string", false, false, null, 160, null, null));
            }
            if (extras.size() >= 8) {
                break;
            }
        }
        return extras;
    }

    private static void add(
            List<FieldBlueprint> fields,
            Set<String> names,
            FieldBlueprint candidate) {
        if (fields.size() >= MAX_FIELDS || !names.add(candidate.name())) {
            return;
        }
        fields.add(candidate);
    }

    private static FieldBlueprint field(
            String name,
            String label,
            String type,
            boolean required,
            boolean unique,
            JsonNode defaultValue,
            Integer maxLength,
            JsonNode options,
            String relationModule) {
        return new FieldBlueprint(
                name, label, type, required, unique, defaultValue, maxLength, options, relationModule, null);
    }

    private static JsonNode stringArray(List<String> values) {
        var array = NODES.arrayNode();
        values.forEach(array::add);
        return array;
    }

    private static JsonNode emptyJsonb() {
        var object = NODES.objectNode();
        object.set("files", NODES.arrayNode());
        return object;
    }

    private static boolean mentions(String lower, String... keywords) {
        for (String keyword : keywords) {
            if (containsPhrase(lower, keyword)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsPhrase(String lower, String keyword) {
        return Pattern.compile("(?:^|[^a-z0-9])" + Pattern.quote(keyword) + "(?:$|[^a-z0-9])")
                .matcher(lower)
                .find();
    }

    private static boolean containsAny(String value, String... parts) {
        for (String part : parts) {
            if (value.contains(part)) {
                return true;
            }
        }
        return false;
    }

    private static String titleCase(String value) {
        String[] words = value.trim().split("\\s+");
        StringBuilder builder = new StringBuilder();
        for (String word : words) {
            if (word.isEmpty()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append(' ');
            }
            builder.append(Character.toUpperCase(word.charAt(0)));
            if (word.length() > 1) {
                builder.append(word.substring(1));
            }
        }
        return builder.toString();
    }

    private record Domain(String moduleName, String labelEn, String labelMs, String... keywords) {}

    /** Draft blueprint plus provenance for the workspace UI. */
    public record Generation(ModuleBlueprint blueprint, String summary, boolean simulated) {}
}
