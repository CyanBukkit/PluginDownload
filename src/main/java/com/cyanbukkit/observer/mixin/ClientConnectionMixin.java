package com.cyanbukkit.observer.mixin;

import com.cyanbukkit.observer.ObserverClient;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelFutureListener;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.NetworkSide;
import net.minecraft.network.packet.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientConnection.class)
public abstract class ClientConnectionMixin {
    @Inject(method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/packet/Packet;)V", at = @At("HEAD"))
    private void observer$receive(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        ClientConnection connection = (ClientConnection) (Object) this;
        if (connection.getSide() == NetworkSide.CLIENTBOUND)
            ObserverClient.observe(connection, "S2C", "decoded_receive", packet);
    }

    // This is a write attempt, NOT proof of delivery or server-side processing.
    @Inject(method = "sendInternal", at = @At("HEAD"))
    private void observer$send(Packet<?> packet, ChannelFutureListener listener, boolean flush, CallbackInfo ci) {
        ClientConnection connection = (ClientConnection) (Object) this;
        if (connection.getSide() == NetworkSide.CLIENTBOUND)
            ObserverClient.observe(connection, "C2S", "write_attempt", packet);
    }
}
