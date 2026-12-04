package com.cyanbukkit.observer;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.cyanbukkit.observer.recording.ObservationFeed;
import net.minecraft.text.Text;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.*;
import net.minecraft.network.packet.s2c.play.*;
import net.minecraft.registry.Registries;

/** Explicit field whitelist. Never serialize arbitrary packet objects or Text/NBT. */
public final class PacketSummary {
    private PacketSummary() {}

    public static Map<String, Object> fields(Packet<?> packet) {
        Map<String, Object> f = new LinkedHashMap<>();
        if (packet instanceof PlayerInteractItemC2SPacket p) {
            f.put("action", "use_item"); f.put("hand", p.getHand().name()); f.put("sequence", p.getSequence());
        } else if (packet instanceof PlayerInteractBlockC2SPacket p) {
            f.put("action", "use_block"); f.put("hand", p.getHand().name()); f.put("sequence", p.getSequence());
        } else if (packet instanceof HandSwingC2SPacket p) {
            f.put("action", "swing"); f.put("hand", p.getHand().name());
        } else if (packet instanceof ClickSlotC2SPacket p) {
            f.put("action", "click_slot"); f.put("sync_id", p.syncId()); f.put("revision", p.revision());
            f.put("slot", p.slot()); f.put("button", p.button()); f.put("click_type", p.actionType().name());
        } else if (packet instanceof CloseHandledScreenC2SPacket p) {
            f.put("action", "close_screen"); f.put("sync_id", p.getSyncId());
            f.put("meaning", "client_close_request_not_server_confirmation");
        } else if (packet instanceof UpdateSelectedSlotC2SPacket p) {
            f.put("action", "select_hotbar_slot"); f.put("selected_slot", p.getSelectedSlot());
        } else if (packet instanceof PlayerActionC2SPacket p) {
            f.put("action", p.getAction().name()); f.put("sequence", p.getSequence());
            f.put("block_pos", Map.of("x", p.getPos().getX(), "y", p.getPos().getY(), "z", p.getPos().getZ()));
            f.put("face", p.getDirection().name());
        } else if (packet instanceof PlayerMoveC2SPacket p) {
            f.put("action", "player_move"); f.put("on_ground", p.isOnGround());
            f.put("horizontal_collision", p.horizontalCollision());
            f.put("changes_position", p.changesPosition()); f.put("changes_look", p.changesLook());
            if (p.changesPosition()) { f.put("x", p.getX(0)); f.put("y", p.getY(0)); f.put("z", p.getZ(0)); }
            if (p.changesLook()) { f.put("yaw", p.getYaw(0)); f.put("pitch", p.getPitch(0)); }
        } else if (packet instanceof ScreenHandlerPropertyUpdateS2CPacket p) {
            f.put("sync_id", p.getSyncId()); f.put("property", p.getPropertyId()); f.put("value", p.getValue());
        } else if (packet instanceof OpenScreenS2CPacket p) {
            f.put("sync_id", p.getSyncId());
            f.put("screen_type", Registries.SCREEN_HANDLER.getId(p.getScreenHandlerType()).toString());
        } else if (packet instanceof ScreenHandlerSlotUpdateS2CPacket p) {
            f.put("sync_id", p.getSyncId()); f.put("revision", p.getRevision());
            f.put("slot", p.getSlot()); f.put("stack", stack(p.getStack()));
        } else if (packet instanceof InventoryS2CPacket p) {
            f.put("sync_id", p.syncId()); f.put("revision", p.revision());
            f.put("stacks", p.contents().stream().limit(ObservationFeed.MAX_MENU_SLOTS).map(PacketSummary::stack).toList());
            f.put("slot_count", p.contents().size());
            f.put("stacks_truncated", p.contents().size() > ObservationFeed.MAX_MENU_SLOTS);
            f.put("cursor", stack(p.cursorStack()));
        } else if (packet instanceof SetPlayerInventoryS2CPacket p) {
            f.put("sync_id", 0); f.put("slot", p.slot()); f.put("stack", stack(p.contents()));
        } else if (packet instanceof SetCursorItemS2CPacket p) {
            f.put("cursor", stack(p.contents()));
        } else if (packet instanceof PlayerActionResponseS2CPacket p) {
            f.put("sequence", p.sequence()); f.put("acknowledgment", "server_sequence_only_not_event_truth");
        } else if (packet instanceof HealthUpdateS2CPacket p) {
            f.put("health", p.getHealth()); f.put("food", p.getFood()); f.put("saturation", p.getSaturation());
        } else if (packet instanceof ExperienceBarUpdateS2CPacket p) {
            f.put("experience_progress", (double) p.getBarProgress());
            f.put("experience_level", p.getExperienceLevel()); f.put("experience_total", p.getExperience());
        } else if (packet instanceof PlayerListHeaderS2CPacket p) {
            f.put("tab_list_received", true); f.put("text_omitted", true); // header/footer 文本仅本地层
        } else if (packet instanceof EntityEquipmentUpdateS2CPacket p) {
            f.put("entity_id", p.getEntityId()); f.put("equipment_count", p.getEquipmentList().size());
            f.put("equipment_slots", p.getEquipmentList().stream()
                    .map(pair -> pair.getFirst().name().toLowerCase(java.util.Locale.ROOT)).toList());
        } else if (packet instanceof CloseScreenS2CPacket p) {
            f.put("sync_id", p.getSyncId());
        } else if (packet instanceof BlockUpdateS2CPacket p) {
            f.put("block_pos", Map.of("x", p.getPos().getX(), "y", p.getPos().getY(), "z", p.getPos().getZ()));
            f.put("block", Registries.BLOCK.getId(p.getState().getBlock()).toString());
        } else if (packet instanceof EntitySpawnS2CPacket p) {
            f.put("entity_id", p.getEntityId()); f.put("entity_type", Registries.ENTITY_TYPE.getId(p.getEntityType()).toString());
        } else if (packet instanceof EntitiesDestroyS2CPacket p) {
            f.put("removed_from_client_view", p.getEntityIds().intStream().boxed().toList());
        } else if (packet instanceof UnloadChunkS2CPacket p) {
            f.put("chunk_unloaded", Map.of("x", p.pos().x, "z", p.pos().z));
            f.put("meaning", "visibility_lost_not_world_deleted");
        } else if (packet instanceof CooldownUpdateS2CPacket p) {
            f.put("cooldown_group", p.cooldownGroup().toString()); f.put("cooldown_ticks", p.cooldown());
        } else if (packet instanceof ScoreboardScoreUpdateS2CPacket p) {
            // Owner/objective names can contain player identifiers; keep only the numeric projection.
            f.put("score_value", p.score()); f.put("identity_omitted", true);
            f.put("has_display_override", p.display().isPresent());
            f.put("has_number_format", p.numberFormat().isPresent());
        } else if (packet instanceof ScoreboardScoreResetS2CPacket p) {
            f.put("score_reset", true); f.put("identity_omitted", true);
        } else if (packet instanceof ScoreboardObjectiveUpdateS2CPacket p) {
            f.put("objective_mode", objectiveMode(p.getMode()));
            f.put("render_type", p.getType().name().toLowerCase(java.util.Locale.ROOT));
            f.put("has_number_format", p.getNumberFormat().isPresent());
            f.put("identity_omitted", true);
        } else if (packet instanceof ScoreboardDisplayS2CPacket p) {
            f.put("display_slot", p.getSlot().asString());
            f.put("objective_cleared", p.getName() == null);
            f.put("identity_omitted", true);
        } else if (packet instanceof TeamS2CPacket p) {
            f.put("team_operation", p.getTeamOperation() == null ? "none" : p.getTeamOperation().name().toLowerCase(java.util.Locale.ROOT));
            f.put("player_list_operation", p.getPlayerListOperation() == null ? "none" : p.getPlayerListOperation().name().toLowerCase(java.util.Locale.ROOT));
            f.put("player_count", p.getPlayerNames().size());
            f.put("identity_omitted", true);
        } else if (packet instanceof GameMessageS2CPacket p) {
            f.put("message_received", true); f.put("text_omitted", true);
            f.put("overlay", p.overlay()); // overlay=true 即 ActionBar 展示
        } else if (packet instanceof OverlayMessageS2CPacket p) {
            f.put("actionbar_received", true); f.put("text_omitted", true);
        } else if (packet instanceof TitleS2CPacket p) {
            f.put("title_received", true); f.put("text_omitted", true);
        } else if (packet instanceof SubtitleS2CPacket p) {
            f.put("subtitle_received", true); f.put("text_omitted", true);
        } else if (packet instanceof TitleFadeS2CPacket p) {
            f.put("fade_in", p.getFadeInTicks()); f.put("stay", p.getStayTicks()); f.put("fade_out", p.getFadeOutTicks());
        } else if (packet instanceof ClearTitleS2CPacket p) {
            f.put("title_cleared", true); f.put("reset_times", p.shouldReset());
        } else if (packet instanceof ChatMessageS2CPacket p) {
            f.put("chat_received", true); f.put("identity_omitted", true);
            f.put("has_unsigned_content", p.unsignedContent() != null);
        } else if (packet instanceof ProfilelessChatMessageS2CPacket p) {
            f.put("chat_received", true); f.put("profileless", true); f.put("text_omitted", true);
        } else if (packet instanceof BossBarS2CPacket p) {
            f.put("identity_omitted", true); // BossBar UUID 不计入脱敏层
            p.accept(new BossBarS2CPacket.Consumer() {
                public void add(java.util.UUID uuid, Text name, float progress, net.minecraft.entity.boss.BossBar.Color color,
                                net.minecraft.entity.boss.BossBar.Style style, boolean darkenSky, boolean dragonMusic, boolean thickenFog) {
                    bossbarCommon(f, "add", progress, color, style, darkenSky, dragonMusic, thickenFog);
                    f.put("text_omitted", true);
                }
                public void remove(java.util.UUID uuid) { f.put("bossbar_action", "remove"); }
                public void updateProgress(java.util.UUID uuid, float progress) { f.put("bossbar_action", "update_progress"); f.put("progress", progress); }
                public void updateName(java.util.UUID uuid, Text name) { f.put("bossbar_action", "update_name"); f.put("text_omitted", true); }
                public void updateStyle(java.util.UUID uuid, net.minecraft.entity.boss.BossBar.Color color, net.minecraft.entity.boss.BossBar.Style style) {
                    f.put("bossbar_action", "update_style");
                    f.put("color", color.name().toLowerCase(java.util.Locale.ROOT));
                    f.put("style", style.name().toLowerCase(java.util.Locale.ROOT));
                }
                public void updateProperties(java.util.UUID uuid, boolean darkenSky, boolean dragonMusic, boolean thickenFog) {
                    f.put("bossbar_action", "update_properties");
                    f.put("darken_sky", darkenSky); f.put("dragon_music", dragonMusic); f.put("thicken_fog", thickenFog);
                }
            });
        } else if (packet instanceof ParticleS2CPacket p) {
            f.put("particle_received", true);
            f.put("particle_type", Registries.PARTICLE_TYPE.getId(p.getParameters().getType()).toString());
            f.put("particle_pos", Map.of("x", p.getX(), "y", p.getY(), "z", p.getZ()));
            f.put("particle_offset", Map.of("x", (double) p.getOffsetX(), "y", (double) p.getOffsetY(), "z", (double) p.getOffsetZ()));
            f.put("particle_speed", (double) p.getSpeed()); f.put("particle_count", p.getCount());
            f.put("force_spawn", p.shouldForceSpawn()); f.put("important", p.isImportant());
        }
        return f;
    }

    private static void bossbarCommon(Map<String, Object> f, String action, float progress,
                                      net.minecraft.entity.boss.BossBar.Color color, net.minecraft.entity.boss.BossBar.Style style,
                                      boolean darkenSky, boolean dragonMusic, boolean thickenFog) {
        f.put("bossbar_action", action); f.put("progress", progress);
        f.put("color", color.name().toLowerCase(java.util.Locale.ROOT));
        f.put("style", style.name().toLowerCase(java.util.Locale.ROOT));
        f.put("darken_sky", darkenSky); f.put("dragon_music", dragonMusic); f.put("thicken_fog", thickenFog);
    }

    /** Complete local ItemStack data. Research and AI use separate bounded, sanitized projections. */
    public static Map<String, Object> localFields(Packet<?> packet) {
        Map<String, Object> f = packet instanceof InventoryS2CPacket ? new LinkedHashMap<>() : fields(packet);
        f.put("local_only", true);
        if (packet instanceof OpenScreenS2CPacket p) {
            Map<String, Object> title = localText(p.getName());
            f.put("title", title.get("plain_text")); f.put("title_text", title);
            f.put("title_raw", LocalMenuCapture.rawText(p.getName()));
            f.put("truncated", title.get("truncated")); f.put("redacted", title.get("redacted"));
        } else if (packet instanceof InventoryS2CPacket p) {
            f.put("sync_id", p.syncId()); f.put("revision", p.revision());
            // No UI slot limit on the authoritative local recording.
            List<Map<String, Object>> stacks = p.contents().stream().map(PacketSummary::localStack).toList();
            f.put("stacks", stacks); f.put("slot_count", p.contents().size());
            f.put("stacks_truncated", stacks.size() < p.contents().size());
            f.put("cursor", localStack(p.cursorStack()));
        } else if (packet instanceof ScreenHandlerSlotUpdateS2CPacket p) {
            f.put("stack", localStack(p.getStack()));
            f.put("slot_index_space", p.getSyncId() == -2 ? "player_inventory" : "screen_handler");
        } else if (packet instanceof SetPlayerInventoryS2CPacket p) {
            f.put("stack", localStack(p.contents()));
            f.put("slot_index_space", "player_inventory");
        } else if (packet instanceof SetCursorItemS2CPacket p) {
            f.put("cursor", localStack(p.contents()));
        } else if (packet instanceof SetTradeOffersS2CPacket p) {
            f.put("sync_id", p.getSyncId()); f.put("level_progress", p.getLevelProgress());
            f.put("experience", p.getExperience()); f.put("leveled", p.isLeveled()); f.put("refreshable", p.isRefreshable());
            f.put("offers_raw", LocalMenuCapture.tradeOffers(p.getOffers()));
            f.put("offers", p.getOffers().stream().map(offer -> Map.of(
                    "first_buy", localStack(offer.getDisplayedFirstBuyItem()),
                    "second_buy", localStack(offer.getDisplayedSecondBuyItem()), "sell", localStack(offer.getSellItem()),
                    "uses", offer.getUses(), "max_uses", offer.getMaxUses(), "disabled", offer.isDisabled())).toList());
        } else if (packet instanceof EntityEquipmentUpdateS2CPacket p) {
            f.put("entity_id", p.getEntityId());
            f.put("equipment", p.getEquipmentList().stream().map(pair -> Map.of(
                    "equipment_slot", pair.getFirst().name(), "stack", localStack(pair.getSecond()))).toList());
        } else if (packet instanceof PlayerListHeaderS2CPacket p) {
            Map<String, Object> header = localText(p.header());
            f.put("tab_header_text", header); f.put("tab_header_raw", LocalMenuCapture.rawText(p.header()));
            Map<String, Object> footer = localText(p.footer());
            f.put("tab_footer_text", footer); f.put("tab_footer_raw", LocalMenuCapture.rawText(p.footer()));
        } else if (packet instanceof CloseHandledScreenC2SPacket p) {
            f.put("sync_id", p.getSyncId()); f.put("meaning", "client_close_request_not_server_confirmation");
        } else if (packet instanceof ScoreboardScoreUpdateS2CPacket p) {
            f.put("score_holder", p.scoreHolderName()); f.put("objective", p.objectiveName());
            p.display().ifPresent(display -> {
                Map<String, Object> text = localText(display);
                f.put("display_text", text); f.put("display_raw", LocalMenuCapture.rawText(display));
            });
            p.numberFormat().ifPresent(format -> f.put("number_format", Registries.NUMBER_FORMAT_TYPE.getId(format.getType()).toString()));
        } else if (packet instanceof ScoreboardScoreResetS2CPacket p) {
            f.put("score_holder", p.scoreHolderName()); f.put("objective", p.objectiveName());
        } else if (packet instanceof ScoreboardObjectiveUpdateS2CPacket p) {
            f.put("objective", p.getName()); f.put("objective_mode", objectiveMode(p.getMode()));
            Map<String, Object> name = localText(p.getDisplayName());
            f.put("display_name", name.get("plain_text")); f.put("display_name_text", name);
            f.put("display_name_raw", LocalMenuCapture.rawText(p.getDisplayName()));
            f.put("render_type", p.getType().name().toLowerCase(java.util.Locale.ROOT));
            p.getNumberFormat().ifPresent(format -> f.put("number_format", Registries.NUMBER_FORMAT_TYPE.getId(format.getType()).toString()));
        } else if (packet instanceof ScoreboardDisplayS2CPacket p) {
            f.put("display_slot", p.getSlot().asString()); f.put("display_slot_id", p.getSlot().getId());
            f.put("objective", p.getName()); f.put("objective_cleared", p.getName() == null);
        } else if (packet instanceof TeamS2CPacket p) {
            f.put("team", p.getTeamName());
            f.put("team_operation", p.getTeamOperation() == null ? "none" : p.getTeamOperation().name().toLowerCase(java.util.Locale.ROOT));
            f.put("player_list_operation", p.getPlayerListOperation() == null ? "none" : p.getPlayerListOperation().name().toLowerCase(java.util.Locale.ROOT));
            f.put("player_names", List.copyOf(p.getPlayerNames()));
            p.getTeam().ifPresent(team -> {
                Map<String, Object> detail = new LinkedHashMap<>();
                Map<String, Object> name = localText(team.getDisplayName());
                detail.put("display_name_text", name); detail.put("display_name_raw", LocalMenuCapture.rawText(team.getDisplayName()));
                Map<String, Object> prefix = localText(team.getPrefix());
                detail.put("prefix_text", prefix); detail.put("prefix_raw", LocalMenuCapture.rawText(team.getPrefix()));
                Map<String, Object> suffix = localText(team.getSuffix());
                detail.put("suffix_text", suffix); detail.put("suffix_raw", LocalMenuCapture.rawText(team.getSuffix()));
                detail.put("color", team.getColor().getName());
                detail.put("nametag_visibility", team.getNameTagVisibilityRule().name().toLowerCase(java.util.Locale.ROOT));
                detail.put("collision_rule", team.getCollisionRule().name().toLowerCase(java.util.Locale.ROOT));
                detail.put("friendly_flags", team.getFriendlyFlagsBitwise());
                f.put("team_details", detail);
            });
        } else if (packet instanceof GameMessageS2CPacket p) {
            f.put("overlay", p.overlay());
            Map<String, Object> text = localText(p.content());
            f.put("message_text", text); f.put("message_raw", LocalMenuCapture.rawText(p.content()));
        } else if (packet instanceof OverlayMessageS2CPacket p) {
            Map<String, Object> text = localText(p.text());
            f.put("actionbar_text", text); f.put("actionbar_raw", LocalMenuCapture.rawText(p.text()));
        } else if (packet instanceof TitleS2CPacket p) {
            Map<String, Object> text = localText(p.text());
            f.put("title_text", text); f.put("title_raw", LocalMenuCapture.rawText(p.text()));
        } else if (packet instanceof SubtitleS2CPacket p) {
            Map<String, Object> text = localText(p.text());
            f.put("subtitle_text", text); f.put("subtitle_raw", LocalMenuCapture.rawText(p.text()));
        } else if (packet instanceof TitleFadeS2CPacket p) {
            f.put("fade_in", p.getFadeInTicks()); f.put("stay", p.getStayTicks()); f.put("fade_out", p.getFadeOutTicks());
        } else if (packet instanceof ClearTitleS2CPacket p) {
            f.put("title_cleared", true); f.put("reset_times", p.shouldReset());
        } else if (packet instanceof ChatMessageS2CPacket p) {
            f.put("sender_uuid", p.sender().toString());
            if (p.unsignedContent() != null) {
                Map<String, Object> text = localText(p.unsignedContent());
                f.put("unsigned_content_text", text); f.put("unsigned_content_raw", LocalMenuCapture.rawText(p.unsignedContent()));
            }
            f.put("has_signature", p.signature() != null);
        } else if (packet instanceof ProfilelessChatMessageS2CPacket p) {
            Map<String, Object> text = localText(p.message());
            f.put("message_text", text); f.put("message_raw", LocalMenuCapture.rawText(p.message()));
        } else if (packet instanceof BossBarS2CPacket p) {
            p.accept(new BossBarS2CPacket.Consumer() {
                public void add(java.util.UUID uuid, Text name, float progress, net.minecraft.entity.boss.BossBar.Color color,
                                net.minecraft.entity.boss.BossBar.Style style, boolean darkenSky, boolean dragonMusic, boolean thickenFog) {
                    bossbarCommon(f, "add", progress, color, style, darkenSky, dragonMusic, thickenFog);
                    f.put("bossbar_id", uuid.toString());
                    Map<String, Object> text = localText(name);
                    f.put("name_text", text); f.put("name_raw", LocalMenuCapture.rawText(name));
                }
                public void remove(java.util.UUID uuid) { f.put("bossbar_action", "remove"); f.put("bossbar_id", uuid.toString()); }
                public void updateProgress(java.util.UUID uuid, float progress) {
                    f.put("bossbar_action", "update_progress"); f.put("bossbar_id", uuid.toString()); f.put("progress", progress);
                }
                public void updateName(java.util.UUID uuid, Text name) {
                    f.put("bossbar_action", "update_name"); f.put("bossbar_id", uuid.toString());
                    Map<String, Object> text = localText(name);
                    f.put("name_text", text); f.put("name_raw", LocalMenuCapture.rawText(name));
                }
                public void updateStyle(java.util.UUID uuid, net.minecraft.entity.boss.BossBar.Color color, net.minecraft.entity.boss.BossBar.Style style) {
                    f.put("bossbar_action", "update_style"); f.put("bossbar_id", uuid.toString());
                    f.put("color", color.name().toLowerCase(java.util.Locale.ROOT));
                    f.put("style", style.name().toLowerCase(java.util.Locale.ROOT));
                }
                public void updateProperties(java.util.UUID uuid, boolean darkenSky, boolean dragonMusic, boolean thickenFog) {
                    f.put("bossbar_action", "update_properties"); f.put("bossbar_id", uuid.toString());
                    f.put("darken_sky", darkenSky); f.put("dragon_music", dragonMusic); f.put("thicken_fog", thickenFog);
                }
            });
        }
        return f;
    }

    private static String objectiveMode(int mode) {
        return switch (mode) {
            case ScoreboardObjectiveUpdateS2CPacket.ADD_MODE -> "create";
            case ScoreboardObjectiveUpdateS2CPacket.REMOVE_MODE -> "remove";
            case ScoreboardObjectiveUpdateS2CPacket.UPDATE_MODE -> "update";
            default -> "unknown";
        };
    }

    /** Useful for applied client-visible state; this remains local_only and is not server fact. */
    public static Map<String, Object> localStack(ItemStack stack) { return LocalMenuCapture.stack(stack); }
    public static Map<String, Object> localText(Text text) { return LocalMenuCapture.text(text); }

    public static Map<String, Object> stack(ItemStack stack) {
        return Map.of("item", Registries.ITEM.getId(stack.getItem()).toString(), "count", stack.getCount());
    }
}
