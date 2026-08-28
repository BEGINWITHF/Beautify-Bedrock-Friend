package com.beautify.bedrock.friend.mixin;

import com.beautify.bedrock.friend.BeautifyBedrockFriendClient;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Avatar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mixin into AvatarRenderer
 * Forces showCape = false for Bedrock players, so their cape is never rendered.
 *
 * In 26.2 the player cape is rendered by CapeLayer: when AvatarRenderState.showCape
 * is true it draws skin.cape().texturePath() using the opaque entitySolid render type.
 * v1 hides Bedrock capes entirely, so we force showCape off after render state extraction.
 */
@Mixin(AvatarRenderer.class)
public abstract class AvatarRendererMixin {

    @Inject(
        at = @At("RETURN"),
        method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V"
    )
    private void disableCapeForBedrock(Avatar avatar, AvatarRenderState renderState, float partialTick, CallbackInfo ci) {
        if (avatar instanceof net.minecraft.world.entity.player.Player player
            && BeautifyBedrockFriendClient.isBedrockPlayer(player.getName().getString())) {
            renderState.showCape = false;
        }
    }
}
