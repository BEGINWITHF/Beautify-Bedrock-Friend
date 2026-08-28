package com.beautify.bedrock.friend;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.multiplayer.ServerData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

/**
 * Beautify Bedrock Friend - Client Mod Initialization
 * Detects Bedrock players via Geyser/Floodgate, caches their skins locally, and loads them in-game.
 * 
 * Storage: .minecraft/versions/<version>/beautifybedrockfriend/<server_name>/<player_name>.png
 * Config: .minecraft/beautifybedrockfriend/prefix.txt (optional, one line: e.g. "BE_")
 */
public class BeautifyBedrockFriendClient implements ClientModInitializer {

    public static final Logger LOGGER = LoggerFactory.getLogger("BeautifyBedrockFriend");

    public static final String MOD_ID = "beautifybedrockfriend";
    public static final String BE_PREFIX_FALLBACK = "BE_";
    public static final String CACHE_DIR_NAME = "beautify_bedrock_friend";
    public static final String PREFIX_CONFIG_FILE = "prefix.txt";

    private static Path GAME_DIR;
    private static Path VERSION_DIR;
    private static String currentServerAddress = "unknown";
    private static String bedrockPrefix = null; // null = auto-detect
    
    private static final HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .executor(Executors.newFixedThreadPool(2))
        .build();

    /** Player UUID -> cached skin file path */
    public static final Map<String, Path> BEDROCK_SKIN_CACHE = new HashMap<>();

    /** Player UUID -> player model type ("slim" or "classic") */
    public static final Map<String, String> BEDROCK_SKIN_MODEL = new HashMap<>();

    /** Player UUID already attempted this session (success or fail), avoid per-tick re-request */
    private static final Set<String> FETCH_ATTEMPTED = new HashSet<>();

    @Override
    public void onInitializeClient() {
        GAME_DIR = FabricLoader.getInstance().getGameDir();

        // In a versioned (isolated) setup, getGameDir() already returns the version folder itself
        // (e.g. .minecraft/versions/26.2-fabric-0.19.3), so do not append versions/<ver>.
        // Put the cache dir directly under GAME_DIR: <gameDir>/beautify_bedrock_friend/<server>/
        VERSION_DIR = GAME_DIR;
        
        LOGGER.info("[BeautifyBedrockFriend] Mod loaded!");
        LOGGER.info("[BeautifyBedrockFriend] Game dir: {}", GAME_DIR);
        LOGGER.info("[BeautifyBedrockFriend] Cache dir: {}", getServerCacheDir());

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            updateServerAddress(client);
            checkBedrockPlayers(client);
        });
    }

    /**
     * Get the configured Bedrock player prefix.
     * Priority:
     * 1. User config file (.minecraft/beautifybedrockfriend/prefix.txt)
     * 2. Auto-detect from Floodgate config (if installed)
     * 3. Fallback: "BE_"
     */
    public static String getBedrockPrefix() {
        if (bedrockPrefix != null) {
            return bedrockPrefix;
        }

        // Priority 1: Read user config file
        Path prefixConfig = GAME_DIR.resolve(CACHE_DIR_NAME).resolve(PREFIX_CONFIG_FILE);
        if (Files.exists(prefixConfig)) {
            try {
                String content = Files.readString(prefixConfig).trim();
                if (!content.isEmpty()) {
                    bedrockPrefix = content;
                    LOGGER.info("[BeautifyBedrockFriend] Using prefix from config: {}", bedrockPrefix);
                    return bedrockPrefix;
                }
            } catch (IOException e) {
                LOGGER.warn("[BeautifyBedrockFriend] Failed to read prefix config: {}", e.getMessage());
            }
        }

        // Priority 2: Auto-detect from Floodgate config
        Path floodgateConfig = GAME_DIR.resolve("plugins").resolve("floodgate").resolve("config.yml");
        if (Files.exists(floodgateConfig)) {
            try {
                String configContent = Files.readString(floodgateConfig);
                // Parse username-prefix from YAML
                for (String line : configContent.split("\n")) {
                    if (line.contains("username-prefix:")) {
                        String[] parts = line.split("username-prefix:");
                        if (parts.length > 1) {
                            String prefix = parts[1].trim().replace("\"", "").replace("'", "");
                            if (!prefix.isEmpty()) {
                                bedrockPrefix = prefix;
                                LOGGER.info("[BeautifyBedrockFriend] Auto-detected Floodgate prefix: {}", bedrockPrefix);
                                return bedrockPrefix;
                            }
                        }
                    }
                }
            } catch (IOException e) {
                LOGGER.warn("[BeautifyBedrockFriend] Failed to read Floodgate config: {}", e.getMessage());
            }
        }

        // Priority 3: Fallback
        bedrockPrefix = BE_PREFIX_FALLBACK;
        LOGGER.info("[BeautifyBedrockFriend] Using fallback prefix: {}", bedrockPrefix);
        return bedrockPrefix;
    }

    /**
     * Check if a player is a Bedrock player based on name prefix.
     */
    public static boolean isBedrockPlayer(String playerName) {
        if (playerName == null) return false;
        String prefix = getBedrockPrefix();
        return playerName.startsWith(prefix);
    }

    /**
     * Get the player's display name without the Bedrock prefix.
     */
    public static String getPlayerNameWithoutPrefix(String playerName) {
        if (playerName == null) return null;
        String prefix = getBedrockPrefix();
        if (playerName.startsWith(prefix)) {
            return playerName.substring(prefix.length());
        }
        return playerName;
    }

    private void updateServerAddress(net.minecraft.client.Minecraft client) {
        ServerData serverData = client.getCurrentServer();
        if (serverData != null && serverData.name != null) {
            currentServerAddress = serverData.name;
        } else {
            currentServerAddress = "singleplayer";
        }
    }

    private static Path getServerCacheDir() {
        String safeServerAddress = currentServerAddress.replaceAll("[\\\\/:*?\"<>|]", "_");
        return VERSION_DIR.resolve(CACHE_DIR_NAME).resolve(safeServerAddress);
    }

    private void checkBedrockPlayers(net.minecraft.client.Minecraft client) {
        if (client.getConnection() == null) {
            return;
        }

        // Skip singleplayer — no Bedrock players possible
        if (client.hasSingleplayerServer()) {
            return;
        }

        for (net.minecraft.client.multiplayer.PlayerInfo playerInfo : client.getConnection().getOnlinePlayers()) {
            String name = playerInfo.getProfile().name();

            if (isBedrockPlayer(name)) {
                String playerUuid = playerInfo.getProfile().id().toString();
                if (!BEDROCK_SKIN_CACHE.containsKey(playerUuid) && !FETCH_ATTEMPTED.contains(playerUuid)) {
                    cacheBedrockSkin(playerInfo);
                }
            }
        }
    }

    private void cacheBedrockSkin(net.minecraft.client.multiplayer.PlayerInfo playerInfo) {
        String playerUuid = playerInfo.getProfile().id().toString();
        String playerName = getPlayerNameWithoutPrefix(playerInfo.getProfile().name());
        Path serverCacheDir = getServerCacheDir();
        Path skinFile = serverCacheDir.resolve(playerName + ".png");

        try {
            if (Files.exists(skinFile)) {
                BEDROCK_SKIN_CACHE.put(playerUuid, skinFile);
                // On cache hit, restore the model type from the companion .model file (avoid wrong arm width)
                Path modelFile = serverCacheDir.resolve(playerName + ".model");
                if (Files.exists(modelFile)) {
                    try {
                        BEDROCK_SKIN_MODEL.put(playerUuid, Files.readString(modelFile).trim());
                    } catch (IOException e) {
                        LOGGER.warn("[BeautifyBedrockFriend] Failed to read model file: {}", e.getMessage());
                    }
                }
                LOGGER.info("[BeautifyBedrockFriend] Skin cached: {} -> {}", playerInfo.getProfile().name(), skinFile.getFileName());
                return;
            }

            // Create directory if it doesn't exist
            Files.createDirectories(serverCacheDir);

            // Fetch skin asynchronously via GeyserMC API (Bedrock skins are not on Mojang servers)
            fetchSkinFromGeyserMC(playerName, playerUuid, skinFile);
        } catch (Exception e) {
            LOGGER.error("[BeautifyBedrockFriend] Failed to cache skin: {}", playerInfo.getProfile().name(), e);
        }
    }

    /**
     * Fetches a Bedrock player's skin via the public GeyserMC API.
     * Bedrock players have no Mojang Java account, so the Mojang session API never
     * returns data (HTTP 204). Must go through the GeyserMC Xbox/XUID pipeline.
     *
     * Pipeline: player name -> XUID -> skin metadata (value, base64) -> decode -> skin URL -> download PNG
     */
    private void fetchSkinFromGeyserMC(String playerName, String uuid, Path savePath) {
        CompletableFuture.runAsync(() -> {
            FETCH_ATTEMPTED.add(uuid);
            try {
                // Step 1: player name -> XUID (GeyserMC caches Bedrock players that joined Geyser servers)
                String xuidUrl = "https://api.geysermc.org/v2/xbox/xuid/" + playerName;
                HttpResponse<String> xuidResp = httpClient.send(
                    HttpRequest.newBuilder().uri(URI.create(xuidUrl)).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
                if (xuidResp.statusCode() != 200) {
                    LOGGER.warn("[BeautifyBedrockFriend] Failed to get XUID for {}: HTTP {}", playerName, xuidResp.statusCode());
                    return;
                }
                // Response shape: {"xuid":2535423785307201}
                String xuid = JsonParser.parseString(xuidResp.body()).getAsJsonObject().get("xuid").getAsString();

                // Step 2: XUID -> skin metadata (contains base64-encoded value)
                String skinUrl = "https://api.geysermc.org/v2/skin/" + xuid;
                HttpResponse<String> skinResp = httpClient.send(
                    HttpRequest.newBuilder().uri(URI.create(skinUrl)).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
                if (skinResp.statusCode() != 200) {
                    LOGGER.warn("[BeautifyBedrockFriend] Failed to get skin metadata for {}: HTTP {}\n{}", playerName, skinResp.statusCode(), skinResp.body());
                    return;
                }
                JsonObject skinJson = JsonParser.parseString(skinResp.body()).getAsJsonObject();

                // Step 3: parse the value field (base64) and decode it
                String base64Textures = skinJson.get("value").getAsString();
                String decoded = new String(java.util.Base64.getDecoder().decode(base64Textures));
                JsonObject decodedJson = JsonParser.parseString(decoded).getAsJsonObject();

                // Step 4: extract skin URL and model type from the decoded JSON
                JsonObject skinTexture = decodedJson.getAsJsonObject("textures").getAsJsonObject("SKIN");
                String textureUrl = skinTexture.get("url").getAsString();
                String model = "classic";
                if (skinTexture.has("metadata") && skinTexture.getAsJsonObject("metadata").has("model")) {
                    model = skinTexture.getAsJsonObject("metadata").get("model").getAsString();
                }
                LOGGER.debug("[BeautifyBedrockFriend] Skin URL for {}: {} (model={})", playerName, textureUrl, model);

                // Step 5: download the actual skin image
                HttpResponse<byte[]> skinDownload = httpClient.send(
                    HttpRequest.newBuilder().uri(URI.create(textureUrl)).timeout(Duration.ofSeconds(15)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
                if (skinDownload.statusCode() != 200) {
                    LOGGER.warn("[BeautifyBedrockFriend] Failed to download skin for {}: HTTP {}", playerName, skinDownload.statusCode());
                    return;
                }

                // Step 6: save to file and write the model type to a companion .model file (restored on cache hit)
                Files.write(savePath, skinDownload.body());
                Files.writeString(savePath.resolveSibling(playerName + ".model"), model);
                BEDROCK_SKIN_CACHE.put(uuid, savePath);
                BEDROCK_SKIN_MODEL.put(uuid, model);
                LOGGER.info("[BeautifyBedrockFriend] Skin saved: {} (model={})", savePath.getFileName(), model);

            } catch (Exception e) {
                LOGGER.error("[BeautifyBedrockFriend] Error fetching skin for {}: {}", playerName, e.getMessage());
            }
        });
    }

    public static Path getCachedSkinPath(String playerUuid) {
        return BEDROCK_SKIN_CACHE.get(playerUuid);
    }
}
