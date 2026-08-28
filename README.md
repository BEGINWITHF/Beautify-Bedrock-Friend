# Beautify Bedrock Friend

A Minecraft 26.2 client-side Fabric mod that lets Java clients see the real skins of Bedrock players who join via Geyser.

## Background

When Bedrock players join a Java server through Geyser/Floodgate, their usernames get a `BE_` prefix. But Bedrock skins live in the Xbox account system — they **do not exist in Mojang's Java account system** — so querying the Mojang session API always returns HTTP 204 and no skin.

This mod solves that: it fetches the real Bedrock skin through the GeyserMC public API, caches it locally, and injects it into rendering.

## Features

- Auto-detects `BE_`-prefixed Bedrock players
- Fetches real Bedrock skins via **GeyserMC API** (Bedrock skins are not on Mojang servers)
- Caches skins to local disk, organized per-server
- Distinguishes **SLIM (thin-arm/Alex)** from **WIDE (thick-arm/Steve)** models
- Rendering: body shows the real skin; cape/elytra are transparent (v1 does not show Bedrock capes)

## Architecture Overview

```mermaid
flowchart TB
    subgraph Client["Minecraft Java Client (26.2)"]
        subgraph Mod["Beautify Bedrock Friend"]
            Init[onInitializeClient] --> Tick[ClientTickEvents.END_CLIENT_TICK]
            Tick --> Detect[Detect BE_ players]
            Detect -->|isBedrockPlayer| Fetch[fetchSkinFromGeyserMC]
            Detect -->|Java player| Skip[Skip]

            subgraph Render["Render Layer"]
                R1[AvatarRenderer<br>extractRenderState] --> R2[ClientAvatarEntity.getSkin]
                R2 --> R3[PlayerSkin.body.texturePath]
                R3 --> R4[TextureManager.getTexture]
                R4 -->|Registered dynamic texture| R5["Body = real skin"]
                R4 -->|Not found| R6[Resource system fallback]
            end
        end
    end

    subgraph GeyserMC["GeyserMC Public API"]
        G1["/v2/xbox/xuid/{name}"] --> G2["/v2/skin/{xuid}"]
    end

    subgraph Storage["Local Cache (self-adapting dir)"]
        S1[beautify_bedrock_friend/]
        S2[server_name/]
        S3[FANKER7658.png + .model]
    end

    Fetch -->|async CompletableFuture| GeyserMC
    Fetch --> Storage
    Storage --> R5

    style Render fill:none,stroke:#1e3a5f,color:#000
    style GeyserMC fill:none,stroke:#2f4f2f,color:#000
    style Storage fill:none,stroke:#5f4f2f,color:#000
```

## Skin Fetch Pipeline (Sequence)

```mermaid
sequenceDiagram
    autonumber
    participant Mod as BeautifyBedrockFriendClient
    participant Tick as END_CLIENT_TICK
    participant Geyser as GeyserMC API
    participant FS as File System

    rect rgba(0,0,0,0)
        note over Mod: Detect Bedrock player (BE_ prefix)
        Tick->>Mod: checkBedrockPlayers()
        Mod->>Mod: isBedrockPlayer(name)?
        Mod->>Mod: playerName = strip "BE_"
    end

    rect rgba(0,0,0,0)
        note over Mod: Fetch via GeyserMC (Bedrock skins are NOT on Mojang)
        Mod->>Geyser: GET /v2/xbox/xuid/{name}
        Geyser-->>Mod: {"xuid": 2535423785307201}
        Mod->>Geyser: GET /v2/skin/{xuid}
        Geyser-->>Mod: {"value": "<base64 textures>"}
        Mod->>Mod: base64 decode → extract url + model(slim/classic)
        Mod->>Geyser: GET {texture_url}
        Geyser-->>Mod: PNG bytes
    end

    rect rgba(0,0,0,0)
        note over Mod: Cache to disk + memory
        Mod->>FS: createDirectories(server_cache_dir)
        Mod->>FS: write FANKER7658.png
        Mod->>FS: write FANKER7658.model
        Mod->>Mod: BEDROCK_SKIN_CACHE.put(uuid, path)
    end
```

## Rendering Mechanism

```mermaid
flowchart LR
    subgraph Render["Render pipeline (per player)"]
        A[AvatarRenderer] --> B[ClientAvatarEntity.getSkin]
        B -->|AbstractClientPlayer.getSkin| C{isBedrockPlayer?}
        C -->|No| D[Original skin]
        C -->|Yes| E{Cached path exists?}
        E -->|No| D
        E -->|Yes| F[Register DynamicTexture<br>into TextureManager]
        F --> G[PlayerSkin.body = ResourceTexture bodyId]
        G --> H[AvatarRenderState.skin]
        H --> I[Body rendered via skin.body]
    end

    subgraph Cape["v1 cape handling"]
        K[AvatarRendererMixin] --> L["showCape = false"]
        L --> M["Cape / elytra use transparent texture"]
    end
```

> **Key insight:** `TextureManager.getTexture(id)` returns **already-registered dynamic textures first** (byPath map), and only falls back to the resource system when not found. The mod registers the cached PNG via `NativeImage` + `DynamicTexture`, then points `PlayerSkin.body` at the same id so the real skin renders. For v1, `AvatarRendererMixin` forces `showCape = false` so Bedrock capes are never drawn.

## Cache Storage Layout

```mermaid
graph TB
    root[gameDir] --> ver[versions/ or .minecraft]
    ver --> bbf[beautify_bedrock_friend/]
    bbf --> srv1[MLJF/]
    bbf --> srv2[NiceServer/]
    srv1 --> f1[Tagin_T.png]
    srv1 --> f2[Tagin_T.model]
    srv2 --> f3[SomePlayer.png]
    srv2 --> f4[SomePlayer.model]

    classDef pfill fill:#3a7bd5,color:#fff
    class root,ver,bbf,srv1,srv2,f1,f2,f3,f4 pfill
```

The cache directory is **self-adapting**, following the actually-launched game version (determined by Fabric Loader's `getGameDir()`):

- Isolated version (e.g. `26.2-fabric-0.19.3`) → `<gameDir>/versions/<version>/`
- Standard edition → `.minecraft/`

## Skin Fetch Pipeline

```
BE_FANKER7658
  → GeyserMC /v2/xbox/xuid/{name}   → XUID (2535423785307201)
  → GeyserMC /v2/skin/{xuid}        → skin metadata value (base64)
  → base64 decode                   → extract skin URL + model type (slim/classic)
  → download PNG                    → cached locally
```

> Note: GeyserMC's skin API only returns `SKIN` (no cape). Querying the Mojang session API with its returned `profileId` can yield `CAPE`, but v1 does not render capes.

## Requirements

- Minecraft 26.2
- Fabric Loader 0.19.3+
- Fabric API
- Java 25+

## Installation

1. Install Fabric Loader (Minecraft 26.2)
2. Download `BeautifyBedrockFriend.jar`
3. Place it in `.minecraft/mods/` (or the isolated version's `mods/`)
4. Launch the game with Fabric

## Building

```bash
./gradlew build
```

Output: `build/libs/BeautifyBedrockFriend.jar`

## Deployment path

After building, deploy to the mods directory of the launched version, e.g.:

```
C:\Program Files\Minecraft\.minecraft\versions\26.2-fabric-0.19.3\mods\BeautifyBedrockFriend.jar
```

## Known limitations (v1)

- Does not render Bedrock capes (cape/elytra are transparent)
- Skins are only queryable from GeyserMC cache after the player has joined a Geyser server

## License

MIT
