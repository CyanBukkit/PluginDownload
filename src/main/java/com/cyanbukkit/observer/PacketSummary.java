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
            f.put("health", p.getHealth()); f.put("food", p.getFood());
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
        } else if (packet instanceof GameMessageS2CPacket p) {
            f.put("message_received", true); f.put("text_omitted", true);
        }
        return f;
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
        } else if (packet instanceof CloseHandledScreenC2SPacket p) {
            f.put("sync_id", p.getSyncId()); f.put("meaning", "client_close_request_not_server_confirmation");
        }
        return f;
    }

    /** Useful for applied client-visible state; this remains local_only and is not server fact. */
    public static Map<String, Object> localStack(ItemStack stack) { return LocalMenuCapture.stack(stack); }
    public static Map<String, Object> localText(Text text) { return LocalMenuCapture.text(text); }

    public static Map<String, Object> stack(ItemStack stack) {
        return Map.of("item", Registries.ITEM.getId(stack.getItem()).toString(), "count", stack.getCount());
    }
}
