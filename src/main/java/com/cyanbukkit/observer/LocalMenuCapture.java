package com.cyanbukkit.observer;

import com.cyanbukkit.observer.recording.LocalCapturePolicy;
import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import net.minecraft.client.MinecraftClient;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.visitor.StringNbtWriter;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.text.TextCodecs;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.component.Component;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.PlainTextContent;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;

/** Complete local ItemStack NBT alongside a separate bounded, redacted UI projection. */
final class LocalMenuCapture {
    static final int MAX_TEXT = 2048;
    static final int MAX_LORE_LINES = 32;
    private static final java.util.concurrent.atomic.AtomicLong CAPTURE_ERRORS = new java.util.concurrent.atomic.AtomicLong();
    static long captureErrors() { return CAPTURE_ERRORS.get(); }
    static void resetCaptureErrors() { CAPTURE_ERRORS.set(0); }
    private static final Set<String> CODEC_UI_COMPONENTS = Set.of(
            "minecraft:max_stack_size", "minecraft:max_damage", "minecraft:damage", "minecraft:unbreakable",
            "minecraft:rarity", "minecraft:enchantment_glint_override", "minecraft:repair_cost",
            "minecraft:dyed_color", "minecraft:item_model", "minecraft:tooltip_style",
            "minecraft:enchantments", "minecraft:stored_enchantments");
    private LocalMenuCapture() {}

    static Map<String, Object> stack(ItemStack stack) {
        return stack(stack, lookup());
    }

    static Map<String, Object> stack(ItemStack stack, RegistryWrapper.WrapperLookup lookup) {
        Map<String, Object> result = new LinkedHashMap<>(uiStack(stack));
        // Never put raw data through the UI redaction/size budget: JSONL is the authoritative copy.
        captureRaw(stack, lookup, result);
        return Collections.unmodifiableMap(result);
    }

    private static RegistryWrapper.WrapperLookup lookup() {
        var client = MinecraftClient.getInstance();
        var handler = client == null ? null : client.getNetworkHandler();
        return handler == null ? null : handler.getRegistryManager();
    }

    private static DynamicOps<NbtElement> nbtOps(RegistryWrapper.WrapperLookup lookup) {
        return lookup == null ? NbtOps.INSTANCE : lookup.getOps(NbtOps.INSTANCE);
    }

    private static String snbt(NbtElement value) {
        // NbtElement.toString() is diagnostic for some array types; the visitor is lossless SNBT.
        var writer = new StringNbtWriter();
        value.accept(writer);
        return writer.getString();
    }

    private static void encode(String field, DataResult<NbtElement> encoded,
                               Map<String, Object> result, List<String> errors) {
        if (encoded.error().isPresent()) errors.add(field + ":codec_error");
        encoded.result().ifPresentOrElse(value -> result.put(field, snbt(value)), () -> {
            if (encoded.error().isEmpty()) errors.add(field + ":no_result");
        });
    }

    private static void captureRaw(ItemStack stack, RegistryWrapper.WrapperLookup lookup, Map<String, Object> result) {
        List<String> errors = new ArrayList<>();
        var ops = nbtOps(lookup);
        List<String> ids = new ArrayList<>(), removed = new ArrayList<>();
        Map<String, String> encodedComponents = new LinkedHashMap<>();
        for (Component<?> component : stack.getComponents()) {
            String id = String.valueOf(Registries.DATA_COMPONENT_TYPE.getId(component.type()));
            ids.add(id);
            if (component.type().shouldSkipSerialization()) {
                errors.add(id + ":no_persistent_codec");
                continue;
            }
            try {
                var encoded = component.encode(ops);
                if (encoded.error().isPresent()) errors.add(id + ":codec_error");
                encoded.result().ifPresent(value -> encodedComponents.put(id, snbt(value)));
            } catch (RuntimeException failure) { errors.add(id + ":encode_exception"); }
        }
        for (var entry : stack.getComponentChanges().entrySet()) {
            if (entry.getValue().isEmpty()) removed.add(String.valueOf(Registries.DATA_COMPONENT_TYPE.getId(entry.getKey())));
        }
        try { encode("item_nbt_snbt", ItemStack.OPTIONAL_CODEC.encodeStart(ops, stack), result, errors); }
        catch (RuntimeException failure) { errors.add("item_nbt_snbt:encode_exception"); }
        try { encode("components_nbt_snbt", net.minecraft.component.ComponentMap.CODEC.encodeStart(ops, stack.getComponents()), result, errors); }
        catch (RuntimeException failure) { errors.add("components_nbt_snbt:encode_exception"); }
        try {
            var custom = stack.get(DataComponentTypes.CUSTOM_DATA);
            result.put("custom_data_present", custom != null);
            result.put("custom_data_snbt", custom == null ? "{}" : snbt(custom.copyNbt()));
        } catch (RuntimeException failure) { errors.add("custom_data_snbt:encode_exception"); }
        result.put("component_ids", List.copyOf(ids));
        result.put("component_nbt_snbt", Collections.unmodifiableMap(encodedComponents));
        result.put("removed_components", List.copyOf(removed));
        result.put("capture_errors", List.copyOf(errors));
        CAPTURE_ERRORS.addAndGet(errors.size());
        result.put("item_data_complete", errors.isEmpty());
        result.put("raw_data_local_only", true);
        result.put("raw_data_redacted", false);
        result.put("raw_data_truncated", false);
        result.put("raw_data_scope", "decoded_client_visible_persistent_itemstack_not_hidden_server_tags_or_raw_network_bytes");
        result.put("component_policy", "all_persistent_components_and_custom_data_nbt_local_only;ui_projection_separately_bounded");
    }

    static Map<String, Object> tradeOffers(net.minecraft.village.TradeOfferList offers) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        try { encode("offers_nbt_snbt", net.minecraft.village.TradeOfferList.CODEC.encodeStart(nbtOps(lookup()), offers), result, errors); }
        catch (RuntimeException failure) { errors.add("offers_nbt_snbt:encode_exception"); }
        result.put("offers_data_complete", errors.isEmpty()); result.put("capture_errors", List.copyOf(errors));
        result.put("raw_data_local_only", true);
        return Collections.unmodifiableMap(result);
    }

    static Map<String, Object> rawText(Text text) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        try { encode("text_nbt_snbt", TextCodecs.CODEC.encodeStart(nbtOps(lookup()), text), result, errors); }
        catch (RuntimeException failure) { errors.add("text_nbt_snbt:encode_exception"); }
        result.put("text_data_complete", errors.isEmpty()); result.put("capture_errors", List.copyOf(errors));
        result.put("raw_data_local_only", true);
        return Collections.unmodifiableMap(result);
    }

    private static Map<String, Object> uiStack(ItemStack stack) {
        Map<String, Object> result = new LinkedHashMap<>(PacketSummary.stack(stack));
        result.put("local_only", true); result.put("empty", stack.isEmpty());
        result.put("binary_payload_complete", false);
        if (stack.isEmpty()) {
            result.put("display_name", ""); result.put("lore", List.of()); result.put("components", Map.of());
            result.put("truncated", false); result.put("redacted", false);
            return Collections.unmodifiableMap(result);
        }
        boolean identity = stack.getComponents().getTypes().stream().anyMatch(type ->
                LocalCapturePolicy.identityComponent(String.valueOf(Registries.DATA_COMPONENT_TYPE.getId(type))));
        Map<String, Object> display = identity ? redactedText("[redacted_profile_display_name]") : text(stack.getName());
        result.put("display_name", display.get("plain_text")); result.put("display_name_text", display);
        List<String> lore = new ArrayList<>();
        List<Map<String, Object>> loreText = new ArrayList<>();
        boolean truncated = Boolean.TRUE.equals(display.get("truncated"));
        boolean redacted = identity || Boolean.TRUE.equals(display.get("redacted"));
        var sourceLore = stack.get(DataComponentTypes.LORE);
        if (sourceLore != null) {
            int remaining = 8192;
            for (Text line : sourceLore.lines()) {
                if (lore.size() >= MAX_LORE_LINES || remaining <= 0) { truncated = true; break; }
                Map<String, Object> captured = text(line, Math.min(MAX_TEXT, remaining));
                String plain = (String) captured.get("plain_text");
                lore.add(plain); loreText.add(captured); remaining -= plain.length();
                truncated |= Boolean.TRUE.equals(captured.get("truncated"));
                redacted |= Boolean.TRUE.equals(captured.get("redacted"));
            }
            result.put("lore_line_count", sourceLore.lines().size());
        }
        result.put("lore", List.copyOf(lore)); result.put("lore_text", List.copyOf(loreText));
        Map<String, Object> components = new LinkedHashMap<>();
        List<String> omitted = new ArrayList<>();
        int componentCount = stack.getComponents().size();
        int visited = 0;
        for (Component<?> component : stack.getComponents()) {
            if (++visited > 64) { truncated = true; break; }
            var identifier = Registries.DATA_COMPONENT_TYPE.getId(component.type());
            String id = identifier == null ? "unknown" : identifier.toString();
            if (LocalCapturePolicy.identityComponent(id)) {
                components.put(id, Map.of("redacted", true, "reason", "personal_profile_or_identity"));
                redacted = true;
            } else if (component.type() == DataComponentTypes.CUSTOM_NAME || component.type() == DataComponentTypes.ITEM_NAME) {
                Map<String, Object> captured = identity ? redactedText("[redacted_profile_name]") : text((Text) component.value());
                components.put(id, captured);
                truncated |= Boolean.TRUE.equals(captured.get("truncated"));
                redacted |= Boolean.TRUE.equals(captured.get("redacted"));
            } else if (component.type() == DataComponentTypes.LORE) {
                components.put(id, Map.of("lines", List.copyOf(loreText), "line_count", sourceLore.lines().size()));
            } else if (component.type() == DataComponentTypes.CUSTOM_MODEL_DATA) {
                var model = stack.get(DataComponentTypes.CUSTOM_MODEL_DATA);
                Map<String, Object> captured = new LinkedHashMap<>();
                captured.put("floats", model.floats().stream().limit(64).toList());
                captured.put("flags", model.flags().stream().limit(64).toList());
                captured.put("colors", model.colors().stream().limit(64).toList());
                List<String> strings = new ArrayList<>();
                for (String s : model.strings().stream().limit(32).toList()) {
                    var safe = LocalCapturePolicy.text(s, 256); strings.add(safe.text());
                    truncated |= safe.truncated(); redacted |= safe.redacted();
                }
                captured.put("strings", List.copyOf(strings));
                truncated |= model.floats().size() > 64 || model.flags().size() > 64
                        || model.colors().size() > 64 || model.strings().size() > 32;
                components.put(id, Collections.unmodifiableMap(captured));
            } else if (component.type() == DataComponentTypes.TOOLTIP_DISPLAY) {
                var tooltip = stack.get(DataComponentTypes.TOOLTIP_DISPLAY);
                components.put(id, Map.of("hide_tooltip", tooltip.hideTooltip(), "hidden_components",
                        tooltip.hiddenComponents().stream().limit(64)
                                .map(t -> String.valueOf(Registries.DATA_COMPONENT_TYPE.getId(t))).toList()));
                truncated |= tooltip.hiddenComponents().size() > 64;
            } else if (CODEC_UI_COMPONENTS.contains(id)) {
                // Only explicitly UI-relevant, identity-free component codecs; never encode CUSTOM_DATA/NBT.
                try {
                    Optional<JsonElement> encoded = component.encode(JsonOps.INSTANCE).result();
                    if (encoded.isPresent()) {
                        JsonBudget budget = new JsonBudget();
                        components.put(id, json(encoded.get(), 0, budget));
                        truncated |= budget.truncated; redacted |= budget.redacted;
                    } else omitted.add(id);
                } catch (RuntimeException error) { omitted.add(id); }
            } else omitted.add(id);
        }
        result.put("components", Collections.unmodifiableMap(components));
        result.put("component_count", componentCount); result.put("omitted_components", List.copyOf(omitted));
        result.put("component_policy", "bounded_ui_whitelist_no_custom_data_nbt_profiles_or_full_binary_payload");
        result.put("tooltip_scope", "name_lore_and_whitelisted_ui_components_not_arbitrary_mod_tooltip_code");
        result.put("truncated", truncated); result.put("redacted", redacted);
        return boundedStack(result);
    }

    /** Conservative serialized-size bound including repeated name/lore/style metadata. */
    private static Map<String, Object> boundedStack(Map<String, Object> source) {
        if (estimatedBytes(source) <= 32768) return Collections.unmodifiableMap(source);
        Map<String, Object> compact = new LinkedHashMap<>(source);
        compact.remove("display_name_text"); compact.remove("lore_text");
        compact.put("truncated", true); compact.put("detail_budget_bytes", 32768);
        compact.put("style_details_omitted", true);
        compact.put("components", Map.of("omitted", "aggregate_item_detail_budget"));
        @SuppressWarnings("unchecked") List<String> lore = new ArrayList<>((List<String>) compact.getOrDefault("lore", List.of()));
        compact.put("lore", lore);
        while (!lore.isEmpty() && estimatedBytes(compact) > 32768) lore.removeLast();
        compact.put("lore", List.copyOf(lore));
        return Collections.unmodifiableMap(compact);
    }

    static long estimatedBytes(Object value) {
        if (value instanceof String s) return 6L * s.length() + 2; // UTF-8/JSON escapes worst case.
        if (value instanceof Map<?, ?> map) {
            long bytes = 2;
            for (var entry : map.entrySet()) bytes += estimatedBytes(entry.getKey()) + estimatedBytes(entry.getValue()) + 2;
            return bytes;
        }
        if (value instanceof List<?> list) { long bytes = 2; for (Object item : list) bytes += estimatedBytes(item) + 1; return bytes; }
        return 32;
    }

    static Map<String, Object> text(Text text) { return text(text, MAX_TEXT); }
    private static Map<String, Object> text(Text text, int limit) {
        if (text == null) return Map.of("plain_text", "", "styled_runs", List.of(), "truncated", false, "redacted", false);
        TextBudget budget = new TextBudget();
        if (!safeContents(text, 0, budget)) return redactedText("[redacted_dynamic_or_identity_text]");
        StringBuilder plain = new StringBuilder();
        List<Map<String, Object>> runs = new ArrayList<>();
        boolean[] flags = new boolean[3]; // truncated, redacted, interactive metadata omitted
        try {
            text.<Boolean>visit((style, source) -> {
                int processingLimit = limit + 256;
                if (plain.length() >= processingLimit || runs.size() >= 64) { flags[0] = true; return Optional.of(true); }
                var safe = LocalCapturePolicy.text(source, Math.max(0, processingLimit - plain.length()));
                plain.append(safe.text()); flags[0] |= safe.truncated(); flags[1] |= safe.redacted();
                flags[2] |= style.getClickEvent() != null || style.getHoverEvent() != null || style.getInsertion() != null;
                Map<String, Object> run = new LinkedHashMap<>();
                run.put("text", safe.text()); run.put("bold", style.isBold()); run.put("italic", style.isItalic());
                run.put("underlined", style.isUnderlined()); run.put("strikethrough", style.isStrikethrough());
                run.put("obfuscated", style.isObfuscated());
                if (style.getColor() != null) run.put("color", style.getColor().getRgb());
                runs.add(Collections.unmodifiableMap(run));
                return flags[0] ? Optional.of(true) : Optional.empty();
            }, Style.EMPTY);
        } catch (RuntimeException failure) { return redactedText("[unavailable_ui_text]"); }
        // An identifier may be split across styled runs. Redact the joined visible text too.
        var joined = LocalCapturePolicy.text(plain.toString(), limit);
        if (joined.redacted() || joined.truncated()) {
            runs.clear(); runs.add(Map.of("text", joined.text())); flags[1] |= joined.redacted();
        }
        flags[0] |= joined.truncated();
        return Map.of("plain_text", joined.text(), "styled_runs", List.copyOf(runs), "truncated", flags[0],
                "redacted", flags[1], "interactive_metadata_omitted", flags[2], "binary_payload_complete", false);
    }

    private static boolean safeContents(Text text, int depth, TextBudget budget) {
        if (depth > 12 || --budget.nodes < 0) return false;
        if (text.getContent() instanceof TranslatableTextContent translatable) {
            for (Object argument : translatable.getArgs()) {
                if (argument instanceof Text child) { if (!safeContents(child, depth + 1, budget)) return false; }
                else if (!(argument == null || argument instanceof String || argument instanceof Number || argument instanceof Boolean)) return false;
            }
        } else if (!(text.getContent() instanceof PlainTextContent)) return false;
        for (Text child : text.getSiblings()) if (!safeContents(child, depth + 1, budget)) return false;
        return true;
    }
    private static Map<String, Object> redactedText(String value) {
        return Map.of("plain_text", value, "styled_runs", List.of(), "truncated", false, "redacted", true,
                "binary_payload_complete", false);
    }
    private static final class TextBudget { int nodes = 128; }
    private static final class JsonBudget { int nodes = 256; int characters = 4096; boolean truncated; boolean redacted; }
    private static Object json(JsonElement value, int depth, JsonBudget budget) {
        if (depth > 6 || --budget.nodes < 0) { budget.truncated = true; return "[truncated]"; }
        if (value.isJsonNull()) return "";
        if (value.isJsonPrimitive()) {
            var primitive = value.getAsJsonPrimitive();
            if (primitive.isBoolean()) return primitive.getAsBoolean();
            if (primitive.isNumber()) return primitive.getAsDouble();
            var safe = LocalCapturePolicy.text(primitive.getAsString(), Math.min(512, Math.max(0, budget.characters)));
            budget.characters -= safe.text().length(); budget.truncated |= safe.truncated(); budget.redacted |= safe.redacted();
            return safe.text();
        }
        if (value.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement element : value.getAsJsonArray()) {
                if (list.size() >= 64 || budget.nodes <= 0) { budget.truncated = true; break; }
                list.add(json(element, depth + 1, budget));
            }
            return List.copyOf(list);
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (var entry : value.getAsJsonObject().entrySet()) {
            if (map.size() >= 32 || budget.nodes <= 0) { budget.truncated = true; break; }
            String key = entry.getKey();
            if (LocalCapturePolicy.identityComponent(key) || key.equalsIgnoreCase("name")) {
                map.put("redacted_identity_field", true); budget.redacted = true;
            } else map.put(LocalCapturePolicy.text(key, 128).text(), json(entry.getValue(), depth + 1, budget));
        }
        return Collections.unmodifiableMap(map);
    }
}
