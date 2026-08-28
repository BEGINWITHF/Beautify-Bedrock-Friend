package com.beautify.bedrock.friend.mixin;

import com.beautify.bedrock.friend.BeautifyBedrockFriendClient;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * Mixin into AbstractClientPlayer
 * Overrides getSkin() to display cached Bedrock player skins.
 *
 * 26.2 render chain: AvatarRenderer calls ClientAvatarEntity.getSkin() (i.e. this method),
 * reads PlayerSkin.body().texturePath(), then TextureManager.getTexture(id).
 * TextureManager returns an already-registered dynamic texture first (byPath map);
 * only if absent does it load from the resource system.
 *
 * So we register the cached PNG as a DynamicTexture in the TextureManager via NativeImage,
 * and point the returned PlayerSkin.body texturePath at that same id so rendering hits it.
 *
 * v1: only render the body skin; cape/elytra use a transparent texture (no Bedrock cape shown).
 */
@Mixin(AbstractClientPlayer.class)
public abstract class AbstractClientPlayerMixin {

    /** Player UUIDs that already registered dynamic textures, to avoid duplicate registration/leaks */
    private static final Set<String> REGISTERED_TEXTURES = new HashSet<>();

    @Inject(
        at = @At("RETURN"),
        method = "getSkin",
        cancellable = true
    )
    private void getSkinOverride(CallbackInfoReturnable<PlayerSkin> cir) {
        AbstractClientPlayer player = (AbstractClientPlayer) (Object) this;

        if (!BeautifyBedrockFriendClient.isBedrockPlayer(player.getName().getString())) {
            return;
        }

        String playerUuid = player.getGameProfile().id().toString();
        Path cachedSkinPath = BeautifyBedrockFriendClient.getCachedSkinPath(playerUuid);

        if (cachedSkinPath != null && Files.exists(cachedSkinPath)) {
            // Stable texture ids derived from the player UUID (body skin + transparent cape)
            Identifier bodyId = Identifier.fromNamespaceAndPath("beautifybedrockfriend", playerUuid);
            Identifier capeId = Identifier.fromNamespaceAndPath("beautifybedrockfriend", playerUuid + "_cape");

            // On first sight of this player, register dynamic textures: body from the cached PNG, cape fully transparent
            if (!REGISTERED_TEXTURES.contains(playerUuid)) {
                try {
                    try (InputStream in = Files.newInputStream(cachedSkinPath)) {
                        NativeImage skinImage = NativeImage.read(in);
                        DynamicTexture skinDyn = new DynamicTexture(() -> bodyId.toString(), skinImage);
                        Minecraft.getInstance().getTextureManager().register(bodyId, skinDyn);
                    }
                    // Transparent cape (v1 does not render Bedrock capes)
                    NativeImage capeImage = new NativeImage(NativeImage.Format.RGBA, 64, 32, false);
                    DynamicTexture capeDyn = new DynamicTexture(() -> capeId.toString(), capeImage);
                    Minecraft.getInstance().getTextureManager().register(capeId, capeDyn);

                    REGISTERED_TEXTURES.add(playerUuid);
                    BeautifyBedrockFriendClient.LOGGER.info(
                        "[BeautifyBedrockFriend] Registered body texture for {} -> {}", playerUuid, bodyId);
                } catch (Exception e) {
                    BeautifyBedrockFriendClient.LOGGER.error(
                        "[BeautifyBedrockFriend] Failed to register texture for {}: {}", playerUuid, e.getMessage());
                    return;
                }
            }

            // Choose SLIM (Alex) or WIDE (Steve) based on the cached model type, default WIDE
            String model = BeautifyBedrockFriendClient.BEDROCK_SKIN_MODEL.getOrDefault(playerUuid, "classic");
            net.minecraft.world.entity.player.PlayerModelType modelType =
                "slim".equals(model)
                    ? net.minecraft.world.entity.player.PlayerModelType.SLIM
                    : net.minecraft.world.entity.player.PlayerModelType.WIDE;

            // Body uses the cached skin; cape/elytra use transparent (v1 hides the cape)
            PlayerSkin cachedSkin = PlayerSkin.insecure(
                new ClientAsset.ResourceTexture(bodyId, bodyId),
                new ClientAsset.ResourceTexture(capeId, capeId),
                new ClientAsset.ResourceTexture(capeId, capeId),
                modelType
            );

            cir.setReturnValue(cachedSkin);
            BeautifyBedrockFriendClient.LOGGER.info(
                "[BeautifyBedrockFriend] Using cached skin: {} -> {} (model={}, cape={})",
                player.getName().getString(),
                cachedSkinPath.getFileName(),
                model,
                capeId
            );
        }
    }
}
