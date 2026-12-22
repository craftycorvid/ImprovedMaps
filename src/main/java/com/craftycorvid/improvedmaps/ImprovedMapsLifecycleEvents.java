package com.craftycorvid.improvedmaps;

import static com.craftycorvid.improvedmaps.ImprovedMaps.MOD_CONFIG;

import java.util.ArrayList;
import java.util.List;
import com.craftycorvid.improvedmaps.internal.ICustomBundleContentBuilder;
import com.craftycorvid.improvedmaps.item.ImprovedMapsItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

// Logic based on
// https://github.com/Pepperoni-Jabroni/MapAtlases/blob/main/src/main/java/pepjebs/mapatlases/lifecycle/MapAtlasesServerLifecycleEvents.java
public final class ImprovedMapsLifecycleEvents {
    public static void ImprovedMapsServerTick(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.isRemoved() || player.isChangingDimension() || player.hasDisconnected())
                continue;
            ItemStack mainHand = player.getItemInHand(InteractionHand.MAIN_HAND);
            if (mainHand.is(ImprovedMapsItems.ATLAS))
                AtlasPlayerHandTick(player, mainHand, EquipmentSlot.MAINHAND);
            ItemStack offHand = player.getItemInHand(InteractionHand.OFF_HAND);
            if (offHand.is(ImprovedMapsItems.ATLAS))
                AtlasPlayerHandTick(player, offHand, EquipmentSlot.OFFHAND);

            if (MOD_CONFIG.server_updateAtlasWhenNotInHand) {
                for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                    ItemStack stack = player.getInventory().getItem(i);
                    if (stack.is(ImprovedMapsItems.ATLAS) &&
                            !stack.equals(mainHand) && !stack.equals(offHand)) {
                        AtlasPlayerHandTick(player, stack, EquipmentSlot.MAINHAND);
                    }
                }
            }
        }
    }

    public static void initializeEmptyAtlas(ServerPlayer player, ItemStack atlas) {
        Boolean initialized = atlas.get(ImprovedMapsComponentTypes.ATLAS_INITIALIZED);
        if (initialized == null || !initialized) {

            atlas.set(ImprovedMapsComponentTypes.ATLAS_INITIALIZED, true);

            BundleContents contents = atlas
                    .getOrDefault(DataComponents.BUNDLE_CONTENTS, BundleContents.EMPTY);
            if (contents.isEmpty()) {
                BundleContents.Mutable builder = BundleContents.EMPTY.asMutable();
                ((ICustomBundleContentBuilder) builder).setMaxSize(MOD_CONFIG.server_atlasMapCapacity);

                int emptyCount = atlas
                        .getOrDefault(ImprovedMapsComponentTypes.ATLAS_EMPTY_MAP_COUNT, 0);

                if (emptyCount > 0 || player.isCreative()) {
                    ItemStack newMap = MapItem.create(player.level(),
                            Mth.floor(player.getX()), Mth.floor(player.getZ()),
                            atlas.getOrDefault(ImprovedMapsComponentTypes.ATLAS_SCALE, (byte) 0),
                            true, false);

                    builder.tryInsert(newMap);
                    atlas.set(DataComponents.BUNDLE_CONTENTS, builder.toImmutable());

                    if (!player.isCreative()) {
                        atlas.set(ImprovedMapsComponentTypes.ATLAS_EMPTY_MAP_COUNT, emptyCount - 1);
                    }
                }
            }
        }
    }

    public static void AtlasPlayerHandTick(ServerPlayer player, ItemStack atlas,
            EquipmentSlot slot) {
        initializeEmptyAtlas(player, atlas);

        ServerLevel world = player.level();
        boolean creationPaused = isMapCreationPaused(player, atlas);
        List<ItemStack> currentDimMapItemStacks = getCurrentDimMapsFromAtlas(world, atlas);
        ItemStack mapStack = getActiveAtlasMap(currentDimMapItemStacks, player);
        if (mapStack == null)
            return;

        MapItemSavedData activeState = MapItem.getSavedData(mapStack, world);
        // Create new Map entries
        if (!creationPaused && isPlayerOutsideAllMapRegions(activeState, player)
                && atlas.getOrDefault(ImprovedMapsComponentTypes.ATLAS_DIMENSION, "")
                        .equals(world.dimension().identifier().toString())) {
            ItemStack newMap = maybeCreateNewMapEntry(player, atlas, activeState,
                    Mth.floor(player.getX()), Mth.floor(player.getZ()));
            if (newMap != null)
                mapStack = newMap;
        }

        if (mapStack.is(Items.FILLED_MAP)) {
            atlas.set(DataComponents.MAP_ID, mapStack.get(DataComponents.MAP_ID));
            mapStack.inventoryTick(world, player, slot);
        }
    }

    // Taking out the map the player is standing on leaves them outside every map left in the atlas,
    // so the next tick would spend an empty map on replacing it - and do so again each time the
    // replacement was taken out. Stop mapping this region until they have left it.
    public static void pauseMapCreation(Player player, ItemStack atlas, MapItemSavedData removedState) {
        if (!(player.level() instanceof ServerLevel world) || removedState == null
                || removedState.dimension != world.dimension()
                || isPlayerOutsideAllMapRegions(removedState, player))
            return;

        // The region a new map would cover, which near a border isn't always the removed map's.
        MapItemSavedData region = MapItemSavedData.createFresh(player.getX(), player.getZ(),
                removedState.scale, false, false, world.dimension());
        atlas.set(ImprovedMapsComponentTypes.ATLAS_PAUSED_REGION,
                new BlockPos(region.centerX, 0, region.centerZ));
    }

    // Whether the player is still in the region pauseMapCreation recorded. Lifts the pause if not.
    private static boolean isMapCreationPaused(ServerPlayer player, ItemStack atlas) {
        BlockPos center = atlas.get(ImprovedMapsComponentTypes.ATLAS_PAUSED_REGION);
        if (center == null)
            return false;
        // Coordinates in another dimension say nothing about having left the region.
        if (!atlas.getOrDefault(ImprovedMapsComponentTypes.ATLAS_DIMENSION, "")
                .equals(player.level().dimension().identifier().toString()))
            return true;
        if (!isPlayerOutsideRegion(center.getX(), center.getZ(),
                atlas.getOrDefault(ImprovedMapsComponentTypes.ATLAS_SCALE, (byte) 0), player))
            return true;

        atlas.remove(ImprovedMapsComponentTypes.ATLAS_PAUSED_REGION);
        return false;
    }

    private static boolean isPlayerOutsideAllMapRegions(MapItemSavedData activeState, Player player) {
        return isPlayerOutsideRegion(activeState.centerX, activeState.centerZ, activeState.scale, player);
    }

    private static boolean isPlayerOutsideRegion(int centerX, int centerZ, byte scale, Player player) {
        int scaleWidthFromCenter = ((1 << scale) * 64) + 8;
        return Math.abs(centerX - player.getX()) > scaleWidthFromCenter
                || Math.abs(centerZ - player.getZ()) > scaleWidthFromCenter;
    }

    public static List<ItemStack> getAllMapsFromAtlas(ServerLevel world, ItemStack atlas) {
        BundleContents bundleContents = atlas
                .getOrDefault(DataComponents.BUNDLE_CONTENTS, BundleContents.EMPTY);
        List<ItemStack> mapStacks = new ArrayList<>();
        ImprovedMapsUtils.bundleStacks(bundleContents).forEach((map) -> {
            if (map.is(Items.FILLED_MAP))
                mapStacks.add(map);
        });
        return mapStacks;
    }

    public static List<ItemStack> getCurrentDimMapsFromAtlas(ServerLevel world, ItemStack atlas) {
        return getAllMapsFromAtlas(world, atlas).stream().filter(map -> {
            MapItemSavedData mapState = MapItem.getSavedData(map, world);
            return mapState != null
                    ? mapState.dimension.identifier()
                            .compareTo(world.dimension().identifier()) == 0
                    : false;
        }).toList();
    }

    public static ItemStack getActiveAtlasMap(List<ItemStack> currentDimMapItemStacks,
            ServerPlayer player) {
        ItemStack minDistStack = null;
        for (ItemStack stack : currentDimMapItemStacks) {
            if (minDistStack == null) {
                minDistStack = stack;
                continue;
            }
            double previous = distanceBetweenMapStateAndPlayer(
                    MapItem.getSavedData(minDistStack, player.level()), player);
            double current = distanceBetweenMapStateAndPlayer(
                    MapItem.getSavedData(stack, player.level()), player);
            if (current < previous) {
                minDistStack = stack;
            }
        }
        return minDistStack;
    }

    public static double distanceBetweenMapStateAndPlayer(MapItemSavedData mapState, Player player) {
        return Math.hypot(Math.abs(mapState.centerX - player.getX()),
                Math.abs(mapState.centerZ - player.getZ()));
    }

    private static ItemStack maybeCreateNewMapEntry(ServerPlayer player, ItemStack atlas,
            MapItemSavedData activeState, int playerX, int playerZ) {
        BundleContents bundleContents = atlas
                .getOrDefault(DataComponents.BUNDLE_CONTENTS, BundleContents.EMPTY);
        // Checked up front: MapItem.create allocates a map id whether or not the map then fits.
        int filledCount = bundleContents.items().stream().mapToInt(ItemStackTemplate::count).sum();
        if (filledCount >= MOD_CONFIG.server_atlasMapCapacity)
            return null;
        BundleContents.Mutable builder = bundleContents.asMutable();
        ((ICustomBundleContentBuilder) builder).setMaxSize(MOD_CONFIG.server_atlasMapCapacity);
        int emptyCount = atlas.getOrDefault(ImprovedMapsComponentTypes.ATLAS_EMPTY_MAP_COUNT, 0);
        if (emptyCount > 0 || player.isCreative()) {
            // Make the map the player is standing on. MapItem.create snaps to the vanilla map
            // grid, so this lines up with every other map in the atlas - don't walk out from the
            // nearest one a cell at a time, that mapped (and paid for) every region in between.
            ItemStack newMap = MapItem.create(player.level(), playerX, playerZ,
                    activeState.scale, true, false);
            builder.tryInsert(newMap);
            atlas.set(DataComponents.BUNDLE_CONTENTS, builder.toImmutable());
            if (!player.isCreative())
                atlas.set(ImprovedMapsComponentTypes.ATLAS_EMPTY_MAP_COUNT, emptyCount - 1);
            return newMap;
        }
        return null;
    }
}
