package net.kinggregv.cheatrecorder.mixin;

import net.kinggregv.cheatrecorder.Moments;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The game's own checks of how players move, at the points where it writes a warning to the log. */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin {
	@Shadow public ServerPlayer player;
	@Shadow private int aboveGroundTickCount;

	// handlePlayerPositionChange since 26.3
	@Inject(method = {"handleMovePlayer", "handlePlayerPositionChange"}, at = @At(value = "INVOKE", remap = false,
			target = "Lorg/slf4j/Logger;warn(Ljava/lang/String;[Ljava/lang/Object;)V"))
	private void cheatrecorder$tooFast(CallbackInfo ci) {
		Moments.movedTooFast(this.player);
	}

	@Inject(method = {"handleMovePlayer", "handlePlayerPositionChange"}, at = @At(value = "INVOKE", remap = false,
			target = "Lorg/slf4j/Logger;warn(Ljava/lang/String;Ljava/lang/Object;)V"))
	private void cheatrecorder$throughBlocks(CallbackInfo ci) {
		Moments.movedThroughBlocks(this.player);
	}

	@Inject(method = "tickPlayer", at = @At("TAIL"))
	private void cheatrecorder$floating(CallbackInfoReturnable<Boolean> cir) {
		Moments.floating(this.player, this.aboveGroundTickCount);
	}
}
