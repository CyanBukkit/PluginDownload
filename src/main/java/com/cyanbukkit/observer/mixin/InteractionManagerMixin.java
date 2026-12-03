package com.cyanbukkit.observer.mixin;

import com.cyanbukkit.observer.ObserverClient;
import java.util.Map;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class InteractionManagerMixin {
    @Inject(method = "interactItem", at = @At("HEAD"))
    private void observer$use(PlayerEntity player, Hand hand, CallbackInfoReturnable<ActionResult> cir) {
        ObserverClient.markAction("use_item", Map.of("hand", hand.name()));
    }
    @Inject(method = "interactBlock", at = @At("HEAD"))
    private void observer$block(ClientPlayerEntity player, Hand hand, BlockHitResult hit, CallbackInfoReturnable<ActionResult> cir) {
        ObserverClient.markAction("use_block", Map.of("hand", hand.name()));
    }
    @Inject(method = "clickSlot", at = @At("HEAD"))
    private void observer$slot(int syncId, int slot, int button, SlotActionType action, PlayerEntity player, CallbackInfo ci) {
        ObserverClient.markAction("click_slot", Map.of("sync_id", syncId, "slot", slot, "button", button, "click_type", action.name()));
    }
    @Inject(method = "attackEntity", at = @At("HEAD"))
    private void observer$attack(PlayerEntity player, Entity entity, CallbackInfo ci) {
        ObserverClient.markAction("attack_entity", Map.of("entity_id", entity.getId()));
    }
    @Inject(method = "interactEntity", at = @At("HEAD"))
    private void observer$entity(PlayerEntity player, Entity entity, Hand hand, CallbackInfoReturnable<ActionResult> cir) {
        ObserverClient.markAction("use_entity", Map.of("entity_id", entity.getId(), "hand", hand.name()));
    }
    @Inject(method = "attackBlock", at = @At("HEAD"))
    private void observer$break(BlockPos pos, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        ObserverClient.markAction("attack_block", Map.of("face", direction.name()));
    }
}
