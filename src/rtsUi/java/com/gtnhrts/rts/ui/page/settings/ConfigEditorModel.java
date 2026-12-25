package com.gtnhrts.rts.ui.page.settings;

import com.gtnhrts.rts.api.config.ConfigOption;
import com.gtnhrts.rts.api.config.ConfigSchema;
import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.api.config.ConfigSnapshot;
import com.gtnhrts.rts.api.config.ConfigType;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.core.diag.Redactor;
import com.gtnhrts.rts.ui.commander.CommanderPageContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Schema-driven editor. It only reads ConfigService and emits UiCommand; it never calls set/reload. */
public final class ConfigEditorModel {
    public record EditOutcome(boolean valid, String code, String messageKey, ConfigRow row) { }
    private final ConfigService service; private final ConfigSnapshot snapshot; private final Map<String,ConfigOption> options = new LinkedHashMap<>();
    private final Map<String,Object> staged = new LinkedHashMap<>(); private final Map<String,String> errors = new LinkedHashMap<>();
    private boolean restartRequired, dirty;
    public ConfigEditorModel(ConfigService service, List<ConfigSchema> schemas) {
        this.service = Objects.requireNonNull(service); Objects.requireNonNull(schemas);
        ConfigSnapshot snap;
        try { snap = Objects.requireNonNull(service.snapshot()); } catch (RuntimeException unavailable) { snap = new ConfigSnapshot(0L, Map.of()); }
        this.snapshot = snap;
        List<ConfigOption> all = new ArrayList<>(); for (ConfigSchema schema : schemas) if (schema != null) for (ConfigOption option : schema.options()) if (option != null) all.add(option);
        all.sort(Comparator.comparing(ConfigOption::key));
        for (ConfigOption option : all) options.put(option.key(), option);
    }
    public boolean dirty() { return dirty; } public boolean restartRequired() { return restartRequired; }
    public List<String> keys() { return List.copyOf(options.keySet()); }
    public ConfigOption option(String key) { return options.get(key); }
    public Map<String,String> errors() { return Map.copyOf(errors); }
    public Object baseValue(String key) { ConfigOption o = options.get(key); if (o == null) return null; if (o.type() == ConfigType.SECRET) return Redactor.MASK; return snapshot.values().containsKey(key) ? snapshot.values().get(key) : o.defaultValue(); }
    public Object displayedValue(String key) { return staged.containsKey(key) ? staged.get(key) : baseValue(key); }
    public ConfigRow row(String key) {
        ConfigOption o = options.get(key); if (o == null) return null; String error = errors.getOrDefault(key, "");
        if (o.type() == ConfigType.SECRET) return new ConfigRow(key, o.labelKey(), o.type(), Redactor.MASK, secretConfigured(key), null, null, o.restartRequired(), error);
        return new ConfigRow(key, o.labelKey(), o.type(), displayedValue(key), false, o.min(), o.max(), o.restartRequired() || (staged.containsKey(key) && o.restartRequired()), error);
    }
    public List<ConfigRow> rows() { List<ConfigRow> out = new ArrayList<>(); for (String key : keys()) out.add(row(key)); return List.copyOf(out); }
    private boolean secretConfigured(String key) { try { return service.secretConfigured(key); } catch (RuntimeException unavailable) { return false; } }
    /** Stage only a validated non-secret value. Invalid input keeps the previous valid value and staged edit. */
    public EditOutcome edit(String key, Object input) {
        ConfigOption option = options.get(key);
        if (option == null) return invalid(key, "rts.ui.settings.error.unknown");
        if (option.type() == ConfigType.SECRET) return invalid(key, "rts.ui.settings.secret.commandOnly");
        Object parsed;
        try { parsed = parse(option.type(), input); } catch (RuntimeException bad) { return invalid(key, "rts.ui.settings.error.type"); }
        if (!inRange(option, parsed)) return invalid(key, "rts.ui.settings.error.range");
        staged.put(key, parsed); errors.remove(key); dirty = true; if (option.restartRequired()) restartRequired = true;
        return new EditOutcome(true, "", "", row(key));
    }
    private EditOutcome invalid(String key, String messageKey) {
        if (options.containsKey(key)) errors.put(key, messageKey); return new EditOutcome(false, "RTS-UI-003", messageKey, options.containsKey(key) ? row(key) : null);
    }
    private static Object parse(ConfigType type, Object input) {
        if (input == null) throw new IllegalArgumentException("null");
        return switch (type) {
            case BOOL -> { if (input instanceof Boolean b) yield b; String s = String.valueOf(input).trim(); if (!s.equalsIgnoreCase("true") && !s.equalsIgnoreCase("false")) throw new IllegalArgumentException("bool"); yield Boolean.parseBoolean(s); }
            case INT -> { long v; if (input instanceof Number n) { double d = n.doubleValue(); if (!Double.isFinite(d) || d != Math.rint(d) || d < Long.MIN_VALUE || d > Long.MAX_VALUE) throw new IllegalArgumentException("int"); v = (long) d; } else { v = Long.parseLong(String.valueOf(input).trim()); } if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) throw new IllegalArgumentException("int range"); yield (int) v; }
            case DOUBLE -> { double v = input instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(input).trim()); if (!Double.isFinite(v)) throw new IllegalArgumentException("double"); yield v; }
            case STRING, ENUM -> { String s = String.valueOf(input); if (s.length() > 1024) throw new IllegalArgumentException("length"); if (type == ConfigType.ENUM && s.isBlank()) throw new IllegalArgumentException("enum"); yield s; }
            case SECRET -> throw new IllegalArgumentException("secret");
        };
    }
    private static boolean inRange(ConfigOption option, Object value) {
        double v = value instanceof Number n ? n.doubleValue() : Double.NaN;
        if (!Double.isFinite(v)) return true;
        if (option.min() instanceof Number min && v < min.doubleValue()) return false;
        if (option.max() instanceof Number max && v > max.doubleValue()) return false;
        return true;
    }
    public UiCommand commandFor(String key, String requestId) {
        ConfigOption option = options.get(key); if (option == null || !staged.containsKey(key) || option.type() == ConfigType.SECRET) throw new IllegalStateException("no staged non-secret edit");
        if (errors.containsKey(key)) throw new IllegalStateException("field has validation error");
        Map<String,Object> args = new LinkedHashMap<>(); args.put("key", key); args.put("value", String.valueOf(staged.get(key)));
        return new UiCommand(Objects.requireNonNull(requestId), CommandOrigin.PLAYER_UI, "rts.settings.set", args, null, false);
    }
    /** The UI emits a command; ConfigService/P015 owns validation, persistence and restart policy. */
    public UiResult submit(CommanderPageContext context, String key, String requestId) { return context.submit(commandFor(key, requestId)); }
    /** Secret replacement/clear is sent only as an opaque command payload and never staged/displayed. */
    public UiCommand secretCommand(String key, String replacement, String requestId) {
        ConfigOption option = options.get(key); if (option == null || option.type() != ConfigType.SECRET) throw new IllegalArgumentException("not a secret option");
        String value = replacement == null ? "" : replacement;
        Map<String,Object> args = new LinkedHashMap<>(); args.put("key", key); args.put("value", value); args.put("secret", "true");
        return new UiCommand(Objects.requireNonNull(requestId), CommandOrigin.PLAYER_UI, "rts.settings.set", args, null, false);
    }
    public List<SettingsPageState.Section> sections() {
        Map<String,List<ConfigRow>> grouped = new TreeMap<>(); for (ConfigRow row : rows()) { ConfigOption o = options.get(row.key()); String id = o.owner().value(); grouped.computeIfAbsent(id, k -> new ArrayList<>()).add(row); }
        List<SettingsPageState.Section> out = new ArrayList<>(); for (Map.Entry<String,List<ConfigRow>> e : grouped.entrySet()) out.add(new SettingsPageState.Section(e.getKey(), "rts.ui.settings.section", e.getValue()));
        return List.copyOf(out);
    }
}
