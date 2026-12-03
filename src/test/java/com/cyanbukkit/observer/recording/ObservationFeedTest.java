package com.cyanbukkit.observer.recording;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ObservationFeedTest {
    private static final Map<String, Object> EMPTY = Map.of("item", "minecraft:air", "count", 0, "empty", true);
    private static final Map<String, Object> DIAMOND = Map.of("item", "minecraft:diamond", "count", 1,
            "display_name", "菜单按钮", "lore", List.of("第一行", "第二行"));

    @Test void eventRingIsBoundedAndCountsAreNotDoubleCountedByDiffs() {
        var feed = new ObservationFeed(3, 2);
        feed.record("packet", "S2C", "minecraft:open_screen", Map.of());
        feed.record("packet", "C2S", "minecraft:use_item", Map.of());
        feed.record("server_projection_diff", "S2C", "", Map.of());
        feed.record("menu_snapshot", "S2C", "", Map.of());
        assertEquals(3, feed.snapshot().size());
        assertEquals(2, feed.snapshot().getFirst().sequence());
        assertEquals(Map.of("S2C", 1L, "C2S", 1L, "STATE", 1L), feed.counts());
    }

    @Test void eventDetailsAreDeeplyImmutableAndIndependentOfCallerMutation() {
        var feed = new ObservationFeed();
        var nested = new HashMap<String, Object>();
        nested.put("title", "before");
        var list = new ArrayList<>(List.of(nested));
        var event = feed.record("packet", "S2C", "test", Map.of("list", list));
        nested.put("title", "after"); list.clear();
        var captured = (List<?>) event.details().get("list");
        assertEquals("before", ((Map<?, ?>) captured.getFirst()).get("title"));
        assertThrows(UnsupportedOperationException.class, () -> event.details().put("other", true));
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) event.details().get("list")).clear());
        assertThrows(UnsupportedOperationException.class, () -> feed.snapshot().clear());
    }

    @Test void unsupportedObjectsAreNeverSerializedByToString() {
        Object dangerous = new Object() { @Override public String toString() { throw new AssertionError("must not run"); } };
        var feed = new ObservationFeed();
        var event = feed.record("packet", "S2C", "test", Map.of("arbitrary", dangerous));
        assertEquals("[unsupported_object_omitted]", event.details().get("arbitrary"));
        assertEquals(true, event.details().get("details_truncated"));
    }

    @Test void largeDetailsHaveExplicitTruncation() {
        var feed = new ObservationFeed();
        var event = feed.record("packet", "S2C", "test", Map.of("text", "x".repeat(20000)));
        assertEquals(true, event.details().get("details_truncated"));
        assertEquals(16384, ((String) event.details().get("text")).length());
    }

    @Test void concurrentWritersProduceUniqueMonotonicEventsAndExactCounters() throws Exception {
        var feed = new ObservationFeed(512, 32);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<Void>> jobs = new ArrayList<>();
            for (int thread = 0; thread < 8; thread++) jobs.add(() -> {
                for (int i = 0; i < 100; i++) feed.record("packet", "S2C", "test", Map.of("i", i));
                return null;
            });
            for (var future : executor.invokeAll(jobs)) future.get();
        }
        assertEquals(800L, feed.counts().get("S2C"));
        assertEquals(512, feed.snapshot().size());
        long previous = 288;
        for (var event : feed.snapshot()) { assertEquals(++previous, event.sequence()); assertTrue(event.elapsedNs() >= 0); }
    }

    @Test void openingThenFullContentsRetainsEveryEmptySlotAndCursor() {
        var feed = new ObservationFeed();
        var opening = open(feed, 7, "商城");
        assertEquals("opening/awaiting_contents", opening.get("status"));
        var full = full(feed, 7, 3, List.of(EMPTY, DIAMOND, EMPTY));
        assertEquals("complete", full.get("status"));
        assertEquals("商城", full.get("title"));
        assertEquals("minecraft:generic_9x1", full.get("screen_type"));
        assertEquals(3, full.get("revision"));
        assertEquals(3, slots(full).size());
        assertEquals(EMPTY, slots(full).getFirst().get("stack"));
        assertEquals(EMPTY, full.get("cursor"));
        assertEquals(true, full.get("cursor_known"));
        assertEquals(true, full.get("contents_complete"));
        assertEquals(false, full.get("binary_payload_complete"));
    }

    @Test void slotUpdatesPreservePriorSnapshotsAndRejectStaleRevision() {
        var feed = new ObservationFeed();
        open(feed, 7, "商城");
        var before = full(feed, 7, 4, List.of(EMPTY, EMPTY));
        var after = feed.acceptPacket("S2C", "minecraft:container_set_slot",
                Map.of("sync_id", 7, "revision", 5, "slot", 1, "stack", DIAMOND));
        assertEquals(EMPTY, slots(before).get(1).get("stack"));
        assertEquals(DIAMOND, slots(after).get(1).get("stack"));
        assertTrue(feed.acceptPacket("S2C", "minecraft:container_set_slot",
                Map.of("sync_id", 7, "revision", 4, "slot", 1, "stack", EMPTY)).isEmpty());
        assertEquals(DIAMOND, slots(feed.currentMenu()).get(1).get("stack"));
    }

    @Test void reusedSyncCreatesGenerationAndDoesNotJoinOldContents() {
        var feed = new ObservationFeed();
        var initial = open(feed, 4, "旧菜单");
        full(feed, 4, 99, List.of(DIAMOND));
        var reopened = open(feed, 4, "新菜单");
        assertNotEquals(initial.get("generation"), reopened.get("generation"));
        assertEquals("新菜单", reopened.get("title"));
        assertTrue(slots(reopened).isEmpty());
        assertEquals(false, reopened.get("cursor_known"));
        assertEquals(-1, reopened.get("revision"));
        assertEquals("complete", full(feed, 4, 0, List.of(EMPTY)).get("status"));
    }

    @Test void preexistingPartialInventoryHasUnknownHolesNotEmptySlots() {
        var feed = new ObservationFeed();
        var partial = feed.acceptPacket("S2C", "minecraft:container_set_slot",
                Map.of("sync_id", 9, "revision", 2, "slot", 2, "stack", DIAMOND));
        assertEquals("unknown", partial.get("status"));
        assertEquals(false, partial.get("title_known"));
        assertEquals(false, partial.get("contents_complete"));
        assertEquals(false, slots(partial).getFirst().get("known"));
        assertEquals(Map.of(), slots(partial).getFirst().get("stack"));
        assertEquals(true, slots(partial).get(2).get("known"));
    }

    @Test void c2sPredictionNeverChangesServerMenuAndCloseNeedsS2c() {
        var feed = new ObservationFeed();
        open(feed, 3, "菜单"); full(feed, 3, 1, List.of(EMPTY));
        assertTrue(feed.acceptPacket("C2S", "minecraft:container_set_slot",
                Map.of("sync_id", 3, "slot", 0, "stack", DIAMOND)).isEmpty());
        assertTrue(feed.acceptPacket("C2S", "minecraft:container_close", Map.of("sync_id", 3)).isEmpty());
        assertEquals(EMPTY, slots(feed.currentMenu()).getFirst().get("stack"));
        assertEquals("closed", feed.acceptPacket("S2C", "minecraft:container_close", Map.of("sync_id", 3)).get("status"));
        assertTrue(feed.currentMenu().isEmpty());
        assertTrue(feed.acceptPacket("S2C", "minecraft:container_close", Map.of("sync_id", 3)).isEmpty());
    }

    @Test void cursorPacketAndLegacyCursorSlotAreTrackedWithoutInventedRevision() {
        var feed = new ObservationFeed();
        open(feed, 3, "菜单"); full(feed, 3, 2, List.of(EMPTY));
        var cursor = feed.acceptPacket("S2C", "minecraft:set_cursor_item", Map.of("cursor", DIAMOND));
        assertEquals(DIAMOND, cursor.get("cursor"));
        assertEquals(2, cursor.get("revision"));
        var legacy = feed.acceptPacket("S2C", "minecraft:container_set_slot",
                Map.of("sync_id", -1, "slot", -1, "stack", EMPTY));
        assertEquals(EMPTY, legacy.get("cursor"));
        assertEquals(3, legacy.get("sync_id"));
    }

    @Test void oversizedInventoryAndSnapshotHistoryAreBoundedWithTruncation() {
        var feed = new ObservationFeed(4, 2);
        open(feed, 1, "菜单");
        var huge = full(feed, 1, 1, java.util.Collections.nCopies(300, EMPTY));
        assertEquals(256, slots(huge).size());
        assertEquals(300, huge.get("slot_count"));
        assertEquals(true, huge.get("truncated"));
        assertEquals(false, huge.get("contents_complete"));
        assertEquals("truncated", huge.get("status"));
        full(feed, 1, 2, List.of(EMPTY));
        assertEquals(1, feed.menus().size()); // Updates aggregate under one generation.
        assertEquals(false, feed.menus().getLast().get("truncated"));
        assertThrows(UnsupportedOperationException.class, () -> slots(huge).clear());
    }

    @Test void differentOpenScreenDoesNotReuseActiveMenuContents() {
        var feed = new ObservationFeed();
        open(feed, 1, "旧菜单"); full(feed, 1, 1, List.of(DIAMOND));
        open(feed, 2, "新菜单");
        assertEquals(2, feed.currentMenu().get("sync_id"));
        assertTrue(slots(feed.currentMenu()).isEmpty());
    }

    @Test void menuSnapshotAggregatesItemDetailTruncationAndRedaction() {
        var feed = new ObservationFeed(); open(feed, 2, "菜单");
        var snapshot = full(feed, 2, 1, List.of(Map.of("item", "minecraft:player_head", "count", 1,
                "truncated", true, "redacted", true)));
        assertEquals(true, snapshot.get("truncated")); assertEquals(true, snapshot.get("redacted"));
        assertEquals("truncated", snapshot.get("status"));
        assertEquals(true, snapshot.get("contents_complete")); // Slot coverage, not a claim about full binary payload.
    }

    @Test void extendingPastFullContentsDoesNotClaimUnknownHolesComplete() {
        var feed = new ObservationFeed(); open(feed, 2, "菜单"); full(feed, 2, 1, List.of(EMPTY));
        var snapshot = feed.acceptPacket("S2C", "minecraft:container_set_slot",
                Map.of("sync_id", 2, "revision", 2, "slot", 3, "stack", DIAMOND));
        assertEquals(false, snapshot.get("contents_complete"));
        assertEquals(false, slots(snapshot).get(1).get("known"));
    }

    @Test void backgroundFloodCannotEvictImportantMenuActionAndStateHistory() {
        var feed = new ObservationFeed(8, 2);
        var menu = feed.record("menu_snapshot", "S2C", "minecraft:open_screen", Map.of("title", "菜单"));
        feed.record("semantic_action", "C2S", "", Map.of("action", "click"));
        feed.record("visible_state_diff", "STATE", "", Map.of("health", 19));
        for (int i = 0; i < 1000; i++) feed.record("packet", "S2C", "minecraft:level_particles", Map.of());
        assertEquals(8, feed.snapshot().size());
        assertEquals(3, feed.importantSnapshot().size());
        assertEquals(menu, feed.importantSnapshot().getFirst());
        assertEquals(1000L, feed.counts().get("S2C"));
        assertThrows(UnsupportedOperationException.class, () -> feed.importantSnapshot().clear());
    }

    @Test void importantRingIsAlsoBoundedAndRetainsNonBackgroundPackets() {
        var feed = new ObservationFeed(3, 2);
        for (int i = 0; i < 20; i++) feed.record("packet", "C2S", "minecraft:container_click", Map.of());
        assertEquals(3, feed.importantSnapshot().size());
        assertTrue(ObservationFeed.isBackgroundPacket("minecraft:move_player_pos_rot"));
        assertFalse(ObservationFeed.isBackgroundPacket("minecraft:container_set_slot"));
    }

    @Test void menuListRetainsDistinctGenerationsRatherThanRepeatedSlotUpdates() {
        var feed = new ObservationFeed(8, 2);
        var first = open(feed, 1, "第一菜单"); full(feed, 1, 1, List.of(EMPTY));
        var second = open(feed, 1, "第二菜单");
        for (int i = 0; i < 100; i++) full(feed, 1, i, List.of(DIAMOND));
        assertEquals(2, feed.menus().size());
        assertEquals(first.get("generation"), feed.menus().getFirst().get("generation"));
        assertEquals(second.get("generation"), feed.menus().getLast().get("generation"));
        assertEquals(99, feed.menus().getLast().get("revision"));
        open(feed, 2, "第三菜单");
        assertEquals(2, feed.menus().size());
        assertEquals("第二菜单", feed.menus().getFirst().get("title"));
    }

    @Test void numericHandlerPropertiesAreBoundedAndResetOnReopen() {
        var feed = new ObservationFeed(); open(feed, 3, "炉子");
        var property = feed.acceptPacket("S2C", "minecraft:container_set_data",
                Map.of("sync_id", 3, "property", 0, "value", 250));
        assertEquals(Map.of("0", 250), property.get("properties"));
        for (int i = 0; i < 70; i++) feed.acceptPacket("S2C", "minecraft:container_set_data",
                Map.of("sync_id", 3, "property", i, "value", i));
        assertEquals(64, ((Map<?, ?>) feed.currentMenu().get("properties")).size());
        assertEquals(true, feed.currentMenu().get("properties_truncated"));
        assertEquals(Map.of(), open(feed, 3, "新炉子").get("properties"));
    }

    @Test void aggregateMenuDetailBudgetPreservesAllSlotIdentities() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        var rich = Map.of("item", "minecraft:diamond", "count", 1, "lore", List.of("x".repeat(16000)));
        var snapshot = full(feed, 1, 1, java.util.Collections.nCopies(256, rich));
        assertEquals(256, slots(snapshot).size());
        assertEquals(true, snapshot.get("contents_complete"));
        assertEquals(true, snapshot.get("items_truncated"));
        for (var slot : slots(snapshot)) assertEquals("minecraft:diamond", ((Map<?, ?>) slot.get("stack")).get("item"));
    }

    @Test void rawItemDataIsDeeplyCopiedAndAggregatesSeparatelyFromSlotCoverage() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        var raw = rawStack(DIAMOND);
        String nbt = "{id:\"minecraft:diamond\",count:1,components:{\"minecraft:custom_data\":{button:7}}}";
        raw.put("item_nbt_snbt", nbt);
        raw.put("components_nbt_snbt", "{\"minecraft:custom_data\":{button:7}}");
        raw.put("custom_data_snbt", "{button:7}");
        raw.put("component_ids", new ArrayList<>(List.of("minecraft:custom_data")));
        raw.put("removed_components", List.of("minecraft:custom_name"));
        var componentNbt = new HashMap<String, Object>();
        componentNbt.put("minecraft:custom_data", "{button:7}");
        raw.put("component_nbt_snbt", componentNbt);
        var snapshot = rawFull(feed, 1, 1, List.of(raw));
        raw.put("item_nbt_snbt", "after"); ((List<?>) raw.get("component_ids")).clear(); componentNbt.clear();
        var captured = (Map<?, ?>) slots(snapshot).getFirst().get("stack");
        assertEquals(nbt, captured.get("item_nbt_snbt"));
        assertEquals(List.of("minecraft:custom_data"), captured.get("component_ids"));
        assertEquals(List.of("minecraft:custom_name"), captured.get("removed_components"));
        assertEquals(Map.of("minecraft:custom_data", "{button:7}"), captured.get("component_nbt_snbt"));
        assertEquals(true, snapshot.get("contents_complete"));
        assertEquals(true, snapshot.get("item_data_complete"));
        assertEquals(false, snapshot.get("binary_payload_complete"));
        assertEquals("complete", snapshot.get("status"));
        assertEquals(false, full(feed, 1, 2, List.of(EMPTY)).get("item_data_complete"));
        assertEquals("complete", feed.currentMenu().get("status")); // Legacy fixtures do not acquire a raw-data claim.
    }

    @Test void boundedSnbtAndCursorCopiesCannotRetainRawCompletenessClaims() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        var raw = rawStack(DIAMOND); raw.put("item_nbt_snbt", "x".repeat(20000));
        var snapshot = rawFull(feed, 1, 1, List.of(raw));
        var captured = (Map<?, ?>) slots(snapshot).getFirst().get("stack");
        assertEquals(16384, ((String) captured.get("item_nbt_snbt")).length());
        assertEquals(List.of("item_nbt_snbt"), captured.get("truncated_fields"));
        assertEquals(false, captured.get("item_data_complete"));
        assertEquals(true, captured.get("raw_data_truncated"));
        assertEquals(true, snapshot.get("contents_complete"));
        assertEquals(false, snapshot.get("item_data_complete"));
        assertEquals(true, snapshot.get("items_truncated"));
        assertEquals("truncated", snapshot.get("status"));
        rawFull(feed, 1, 2, List.of(rawStack(EMPTY)));
        var cursor = feed.acceptPacket("S2C", "minecraft:set_cursor_item", Map.of("cursor", raw));
        assertEquals(false, ((Map<?, ?>) cursor.get("cursor")).get("item_data_complete"));
        assertEquals(false, cursor.get("item_data_complete"));
    }

    @Test void nestedAndAggregateEventBudgetTruncationPropagatesToContainingItems() {
        var feed = new ObservationFeed();
        var first = rawStack(DIAMOND);
        for (int i = 0; i < 4; i++) first.put("data" + i, "x".repeat(16000));
        var second = rawStack(DIAMOND); second.put("custom_data_snbt", "y".repeat(8000));
        var event = feed.record("packet", "S2C", "minecraft:container_set_content", Map.of("stacks", List.of(first, second)));
        var captured = (List<?>) event.details().get("stacks");
        assertEquals(true, event.details().get("details_truncated"));
        assertEquals(false, ((Map<?, ?>) captured.get(1)).get("item_data_complete"));
        assertTrue(((List<?>) ((Map<?, ?>) captured.get(1)).get("truncated_fields")).contains("custom_data_snbt"));

        Object deep = "leaf";
        for (int i = 0; i < 14; i++) deep = Map.of("child", deep);
        var raw = rawStack(DIAMOND); raw.put("nested", deep);
        open(feed, 1, "菜单");
        var snapshot = rawFull(feed, 1, 1, List.of(raw));
        var item = (Map<?, ?>) slots(snapshot).getFirst().get("stack");
        assertEquals(List.of("nested"), item.get("truncated_fields"));
        assertEquals(false, item.get("item_data_complete"));
        assertEquals(false, snapshot.get("item_data_complete"));
    }

    @Test void containerBudgetsAndUnsupportedValuesAreExplicitlyMarked() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        List<Object> omittedValues = List.of(java.util.Collections.nCopies(513, "value"),
                Map.of("x".repeat(129), "value"), new Object(), new java.math.BigInteger("1"));
        for (int i = 0; i < omittedValues.size(); i++) {
            var raw = rawStack(DIAMOND); raw.put("extra", omittedValues.get(i));
            var snapshot = rawFull(feed, 1, i, List.of(raw));
            var captured = (Map<?, ?>) slots(snapshot).getFirst().get("stack");
            assertEquals(List.of("extra"), captured.get("truncated_fields"));
            assertEquals(false, captured.get("item_data_complete"));
            assertEquals("truncated", snapshot.get("status"));
        }
        var manyFields = rawStack(DIAMOND);
        for (int i = 0; i < 100; i++) manyFields.put("extra" + i, i);
        var snapshot = rawFull(feed, 1, 5, List.of(manyFields));
        var captured = (Map<?, ?>) slots(snapshot).getFirst().get("stack");
        assertEquals(false, captured.get("item_data_complete"));
        assertTrue(((List<?>) captured.get("truncated_fields")).contains("[remaining_fields]"));
    }

    @Test void failedOrOmittedRawCapturesArePartialAndCanBeReplacedByCompleteData() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        for (var failure : List.of(Map.of("item_data_complete", false),
                Map.of("capture_errors", List.of("item_nbt_encode_failed")), Map.of("omitted", "capture_failed"))) {
            var raw = rawStack(DIAMOND); raw.putAll(failure);
            var snapshot = rawFull(feed, 1, 1, List.of(raw));
            assertEquals(true, snapshot.get("contents_complete"));
            assertEquals(false, snapshot.get("item_data_complete"));
            assertEquals("partial", snapshot.get("status"));
        }
        var mixed = rawFull(feed, 1, 2, List.of(rawStack(DIAMOND), EMPTY));
        assertEquals(false, mixed.get("item_data_complete"));
        assertEquals("partial", mixed.get("status"));
        var fixed = rawFull(feed, 1, 3, List.of(rawStack(DIAMOND), rawStack(EMPTY)));
        assertEquals(true, fixed.get("item_data_complete"));
        assertEquals("complete", fixed.get("status"));
    }

    @Test void missingContentsOrCursorCannotRemainComplete() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        rawFull(feed, 1, 1, List.of(rawStack(DIAMOND)));
        var failed = feed.acceptPacket("S2C", "minecraft:container_set_content",
                Map.of("sync_id", 1, "revision", 2, "capture_errors", List.of("stacks_unavailable")));
        assertEquals(false, failed.get("contents_complete"));
        assertEquals(false, failed.get("item_data_complete"));
        assertEquals("partial", failed.get("status"));
        assertTrue(slots(failed).isEmpty());
        var missingCursor = feed.acceptPacket("S2C", "minecraft:container_set_content",
                Map.of("sync_id", 1, "revision", 3, "stacks", List.of(rawStack(DIAMOND))));
        assertEquals(true, missingCursor.get("contents_complete"));
        assertEquals(false, missingCursor.get("item_data_complete"));
        assertEquals("partial", missingCursor.get("status"));
    }

    @Test void packetLevelCaptureFailureOverridesAnOtherwiseCompleteStack() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单"); rawFull(feed, 1, 1, List.of(rawStack(DIAMOND)));
        var slot = feed.acceptPacket("S2C", "minecraft:container_set_slot", Map.of("sync_id", 1,
                "revision", 2, "slot", 0, "stack", rawStack(DIAMOND), "capture_errors", List.of("decode_failed")));
        assertEquals(false, slot.get("item_data_complete"));
        assertEquals("partial", slot.get("status"));
        rawFull(feed, 1, 3, List.of(rawStack(DIAMOND)));
        var cursor = feed.acceptPacket("S2C", "minecraft:set_cursor_item",
                Map.of("cursor", rawStack(EMPTY), "capture_errors", List.of("decode_failed")));
        assertEquals(false, cursor.get("item_data_complete"));
        assertEquals("partial", cursor.get("status"));
    }

    @Test void missingSlotAndCursorUpdatesInvalidatePriorCapturedItems() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        rawFull(feed, 1, 1, List.of(rawStack(DIAMOND)));
        var missing = feed.acceptPacket("S2C", "minecraft:container_set_slot",
                Map.of("sync_id", 1, "revision", 2, "slot", 0));
        assertEquals(false, missing.get("item_data_complete"));
        assertEquals("partial", missing.get("status"));
        assertNotEquals(DIAMOND, slots(missing).getFirst().get("stack"));
        rawFull(feed, 1, 3, List.of(rawStack(DIAMOND)));
        var cursor = feed.acceptPacket("S2C", "minecraft:set_cursor_item", Map.of());
        assertEquals(false, cursor.get("cursor_known"));
        assertEquals(false, cursor.get("item_data_complete"));
        assertEquals("partial", cursor.get("status"));
    }

    @Test void aggregateItemBudgetAndEventBudgetRevokeCompletenessWithoutLosingSlotIdentity() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        var raw = rawStack(DIAMOND); raw.put("item_nbt_snbt", "x".repeat(16000));
        var snapshot = rawFull(feed, 1, 1, java.util.Collections.nCopies(256, raw));
        assertEquals(true, snapshot.get("contents_complete"));
        assertEquals(false, snapshot.get("item_data_complete"));
        assertEquals(true, snapshot.get("items_truncated"));
        for (var slot : slots(snapshot)) assertEquals("minecraft:diamond", ((Map<?, ?>) slot.get("stack")).get("item"));

        var complete = rawFull(feed, 1, 2, java.util.Collections.nCopies(8, raw));
        assertEquals(true, complete.get("item_data_complete"));
        var event = feed.record("menu_snapshot", "S2C", "minecraft:container_set_content", complete);
        assertEquals(false, event.details().get("item_data_complete"));
        assertEquals("truncated", event.details().get("status"));
    }

    @Test void playerInventoryIndexesMapToSyncZeroWithoutTouchingTheOpenContainer() {
        var feed = new ObservationFeed(); open(feed, 7, "菜单"); full(feed, 7, 10, List.of(EMPTY));
        full(feed, 0, 30, java.util.Collections.nCopies(46, EMPTY));
        for (int index = 0; index <= 40; index++) {
            var stack = Map.of("item", "minecraft:diamond", "count", index + 1);
            var snapshot = feed.acceptPacket("S2C", "minecraft:set_player_inventory", Map.of("slot", index, "stack", stack));
            int mapped = index < 9 ? index + 36 : index < 36 ? index : index < 40 ? 44 - index : 45;
            assertEquals(0, snapshot.get("sync_id"));
            assertEquals(stack, slots(snapshot).get(mapped).get("stack"));
            assertEquals(30, snapshot.get("revision"));
        }
        var legacy = feed.acceptPacket("S2C", "minecraft:container_set_slot",
                Map.of("sync_id", -2, "revision", 0, "slot", 0, "stack", DIAMOND));
        assertEquals(DIAMOND, slots(legacy).get(36).get("stack"));
        assertEquals(30, legacy.get("revision"));
        assertEquals(EMPTY, slots(legacy).get(0).get("stack")); // Crafting result is not PlayerInventory slot 0.
        assertEquals(EMPTY, slots(feed.currentMenu()).getFirst().get("stack"));
        assertEquals(7, feed.currentMenu().get("sync_id"));
        assertTrue(feed.acceptPacket("S2C", "minecraft:player_inventory", Map.of("slot", 41, "stack", DIAMOND)).isEmpty());
    }

    @Test void sameRevisionUpdatesMultipleSlotsAndRevisionWrapRejectsOlderPackets() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单"); full(feed, 1, 32767, List.of(EMPTY, EMPTY));
        var first = feed.acceptPacket("S2C", "minecraft:container_set_slot",
                Map.of("sync_id", 1, "revision", 0, "slot", 0, "stack", DIAMOND));
        assertEquals(0, first.get("revision"));
        var second = feed.acceptPacket("S2C", "minecraft:container_set_slot",
                Map.of("sync_id", 1, "revision", 0, "slot", 1, "stack", DIAMOND));
        assertEquals(DIAMOND, slots(second).get(0).get("stack"));
        assertEquals(DIAMOND, slots(second).get(1).get("stack"));
        assertTrue(feed.acceptPacket("S2C", "minecraft:container_set_slot",
                Map.of("sync_id", 1, "revision", 32767, "slot", 0, "stack", EMPTY)).isEmpty());
        assertTrue(full(feed, 1, 32766, List.of(EMPTY, EMPTY)).isEmpty());
        assertEquals(DIAMOND, slots(feed.currentMenu()).getFirst().get("stack"));
        assertEquals("complete", full(feed, 1, 0, List.of(EMPTY, EMPTY)).get("status"));
        assertEquals(1, full(feed, 1, 1, List.of(DIAMOND, EMPTY)).get("revision"));
        assertEquals(1, full(feed, 1, -1, List.of(EMPTY, EMPTY)).get("revision")); // No revision does not erase the guard.
    }

    @Test void fullContentsRevisionCanWrapAndHalfCycleIsRejectedAsAmbiguous() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单"); full(feed, 1, 32767, List.of(EMPTY));
        assertEquals(0, full(feed, 1, 0, List.of(DIAMOND)).get("revision"));
        assertTrue(full(feed, 1, 16384, List.of(EMPTY)).isEmpty());
        assertEquals(DIAMOND, slots(feed.currentMenu()).getFirst().get("stack"));
    }

    @Test void uiSummaryTruncationDoesNotInvalidateCompleteRawItemData() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        var stack = Map.<String, Object>of("item", "minecraft:stone", "count", 1,
                "item_data_complete", true, "raw_data_truncated", false, "truncated", true,
                "redacted", true, "capture_errors", List.of(), "item_nbt_snbt", "{id:\"minecraft:stone\",count:1}");
        var snapshot = feed.acceptPacket("S2C", "minecraft:inventory", Map.of("sync_id", 1,
                "revision", 1, "stacks", List.of(stack), "cursor", stack));
        assertEquals(true, snapshot.get("item_data_complete"));
        assertEquals(true, snapshot.get("items_truncated"));
        assertEquals(true, snapshot.get("contents_complete"));
    }

    @Test void freezingOnlyOldUiFieldsDoesNotInvalidatePreservedRawData() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        var raw = rawStack(DIAMOND);
        raw.put("display_name", "x".repeat(20000));
        raw.put("components", Map.of("minecraft:custom_name", "y".repeat(20000)));
        raw.put("omitted_components", List.of("minecraft:custom_data"));
        var snapshot = rawFull(feed, 1, 1, List.of(raw));
        var captured = (Map<?, ?>) slots(snapshot).getFirst().get("stack");
        assertEquals(true, captured.get("details_truncated"));
        assertEquals(List.of("display_name", "components"), captured.get("truncated_fields"));
        assertEquals(true, captured.get("item_data_complete"));
        assertEquals(false, captured.get("raw_data_truncated"));
        assertEquals(true, snapshot.get("item_data_complete"));
        assertEquals("truncated", snapshot.get("status"));
        var event = feed.record("menu_snapshot", "S2C", "minecraft:container_set_content", snapshot);
        assertEquals(true, event.details().get("item_data_complete"));
    }

    @Test void eachRawComponentSnbtBudgetTruncationInvalidatesRawCompleteness() {
        var feed = new ObservationFeed(); open(feed, 1, "菜单");
        var raw = rawStack(DIAMOND);
        raw.put("component_nbt_snbt", Map.of("minecraft:custom_data", "x".repeat(20000)));
        var snapshot = rawFull(feed, 1, 1, List.of(raw));
        var captured = (Map<?, ?>) slots(snapshot).getFirst().get("stack");
        assertEquals(List.of("component_nbt_snbt"), captured.get("truncated_fields"));
        assertEquals(false, captured.get("item_data_complete"));
        assertEquals(true, captured.get("raw_data_truncated"));
        assertEquals(false, snapshot.get("item_data_complete"));
    }

    @Test void resetDropsAllSessionStateAndRestartsSequence() {
        var feed = new ObservationFeed();
        feed.record("packet", "S2C", "test", Map.of()); open(feed, 1, "菜单");
        feed.reset();
        assertTrue(feed.snapshot().isEmpty()); assertTrue(feed.menus().isEmpty()); assertTrue(feed.currentMenu().isEmpty());
        assertEquals(Map.of("S2C", 0L, "C2S", 0L, "STATE", 0L), feed.counts());
        assertEquals(1L, feed.record("packet", "C2S", "test", Map.of()).sequence());
    }

    private static Map<String, Object> open(ObservationFeed feed, int sync, String title) {
        return feed.acceptPacket("S2C", "minecraft:open_screen",
                Map.of("sync_id", sync, "screen_type", "minecraft:generic_9x1", "title", title));
    }
    private static Map<String, Object> full(ObservationFeed feed, int sync, int revision, List<?> stacks) {
        return feed.acceptPacket("S2C", "minecraft:container_set_content",
                Map.of("sync_id", sync, "revision", revision, "stacks", stacks, "cursor", EMPTY));
    }
    private static Map<String, Object> rawStack(Map<String, ?> stack) {
        var raw = new java.util.LinkedHashMap<String, Object>(stack);
        raw.put("item_data_complete", true);
        raw.put("item_nbt_snbt", "{id:\"" + stack.get("item") + "\",count:" + stack.get("count") + "}");
        raw.put("capture_errors", List.of());
        raw.put("raw_data_truncated", false);
        raw.put("raw_data_redacted", false);
        raw.put("binary_payload_complete", false);
        return raw;
    }
    private static Map<String, Object> rawFull(ObservationFeed feed, int sync, int revision, List<?> stacks) {
        return feed.acceptPacket("S2C", "minecraft:container_set_content",
                Map.of("sync_id", sync, "revision", revision, "stacks", stacks, "cursor", rawStack(EMPTY)));
    }
    @SuppressWarnings("unchecked") private static List<Map<String, Object>> slots(Map<String, Object> snapshot) {
        return (List<Map<String, Object>>) snapshot.get("slots");
    }
}
