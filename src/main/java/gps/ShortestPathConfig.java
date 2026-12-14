package gps;

import java.awt.*;
import net.runelite.client.config.*;

@SuppressWarnings("SameReturnValue") @ConfigGroup(ShortestPathPlugin.CONFIG_GROUP)
public interface ShortestPathConfig extends Config {
    String METHOD_COST_DESCRIPTION = "Run-tile cost added when a route uses ";
    String METHOD_COST_HELP = "Adjust the cost per use in run tiles. Two tiles equal one tick. "
        + "Zero uses travel time alone. Positive values discourage this method and negative values favour it.";

    @ConfigSection(name = "Settings", position = 0, description = "Pathfinding options")
    String sectionSettings = "sectionSettings";

    @ConfigItem(hidden = true, keyName = "avoidWilderness", name = "Avoid the wilderness",
        description = "Avoid the Wilderness unless the destination is inside.")
    default boolean avoidWilderness() { return true; }

    @ConfigItem(keyName = "defaultRouteCount", name = "Routes per page", position = 1, section = sectionSettings,
        description = "Routes listed per search. Click + to show another page.")
    @Range(min = 1, max = 25) default int defaultRouteCount() {
        return 10;
    }

    @ConfigItem(hidden = true, keyName = "useSailing", name = "Use sailing routes",
        description = "Sail your boat between moorings and berths. Estimates assume a mid-tier hull.")
    default boolean useSailing() { return true; }

    @ConfigItem(hidden = true, keyName = "sailingTeleportAbandon", name = "Teleports may abandon the boat",
        description = "Allow teleporting from your boat at sea. Turn off to disembark only at moorings and berths.")
    default boolean sailingTeleportAbandon() { return false; }

    @ConfigItem(hidden = true, keyName = "sailingAssumeSummon", name = "Assume Summon Boat spell",
        description = "Board your own boat at another mooring with Summon Boat (56 Magic and Pandemonium).")
    default boolean sailingAssumeSummon() { return false; }

    @ConfigItem(hidden = true, keyName = "sailingKeepSailing", name = "Keep sailing while at the helm",
        description = "At the helm, list routes that stay at sea before routes that leave the boat.")
    default boolean sailingKeepSailing() { return true; }

    @ConfigItem(hidden = true, keyName = "useHotAirBalloons", name = "Use balloon routes",
        description = "Flights use a log from your inventory or station storage and require Enlightened Journey.")
    default boolean useHotAirBalloons() { return true; }

    @ConfigItem(keyName = "canoeAxeStored", name = "Axe stored at a canoe station", position = 11, section = sectionSettings,
        description = "A stored axe works at every canoe station. Storing or withdrawing it updates this setting.")
    default boolean canoeAxeStored() { return false; }

    @ConfigItem(hidden = true, keyName = "useSpiritTrees", name = "Use spirit trees", description = "Include spirit trees")
    default boolean useSpiritTrees() { return true; }

    @ConfigItem(hidden = true, keyName = "spiritTreeSmartMode", name = "Smart tracking",
        description = "Use planted trees confirmed by the Travel menu. Turn off to assume all are grown.")
    default boolean spiritTreeSmartMode() { return true; }

    @ConfigItem(hidden = true, keyName = "pohSmartDetect", name = "Automatically scan my house",
        description = "Update detected furniture when you visit your house. Choose Scan my house to replace all furniture choices.")
    default boolean pohSmartDetect() { return true; }

    @ConfigItem(hidden = true, keyName = "hideWarningBanners", name = "Hide panel warning banners",
        description = "Fold warnings into the warning count.")
    default boolean hideWarningBanners() { return false; }

    @ConfigItem(hidden = true, keyName = "rememberBank", name = "Remember between sessions",
        description = "Use this character's last full bank for + Bank routes after login.")
    default boolean rememberBank() { return true; }

    @ConfigItem(hidden = true, keyName = "useTeleportationItems", name = "Use teleportation items",
        description = "Permanent modes exclude consumables. All modes skip skill, quest and item checks.")
    default TeleportationItem useTeleportationItems() { return TeleportationItem.INVENTORY_NON_CONSUMABLE; }

    @ConfigItem(keyName = "useSeasonalTransports", name = "Enable seasonal transports", position = 22, section = sectionSettings,
        description = "Show Leagues transports throughout GPS. Enable on seasonal worlds only.")
    default boolean useSeasonalTransports() { return false; }

    @ConfigItem(hidden = true, keyName = "includeBankPath", name = "Include path to bank",
        description = "Route through the nearest bank to withdraw teleport items.")
    default boolean includeBankPath() { return false; }

    @ConfigItem(hidden = true, keyName = "balloonSmartMode", name = "Smart Log storage",
        description = "Use logs in station storage for balloon routes. Turn off to require a carried log.")
    default boolean balloonSmartMode() { return true; }

    @Range(max = 100) @ConfigItem(hidden = true, keyName = "balloonLogWarningThreshold", name = "Warn below",
        description = "Warn when an unlocked route's Log storage falls below this many logs; 0 never warns")
    default int balloonLogWarningThreshold() { return 10; }

    @ConfigItem(hidden = true, keyName = "currencyThreshold", name = "Currency threshold",
        description = "Most coins, trading sticks, ecto-tokens or warrior guild tokens one transport may cost")
    default int currencyThreshold() { return 100000; }

    @ConfigItem(keyName = "autoRecalculate", name = "Auto-recalculate route", position = 25, section = sectionSettings,
        description = "Recalculate beyond the set distance. Turn off for warnings only.")
    default boolean autoRecalculate() { return true; }

    @ConfigItem(keyName = "cancelInstead", name = "Cancel instead of recalculating", position = 26, section = sectionSettings,
        description = "Cancel the route when you cross the recalculate distance.")
    default boolean cancelInstead() { return false; }

    @Range(min = -1, max = 20000)
    @ConfigItem(keyName = "recalculateDistance", name = "Recalculate distance", position = 27, section = sectionSettings,
        description = "Tiles off route before recalculating. Use -1 to disable.")
    default int recalculateDistance() { return 18; }

    @Range(min = 0, max = 20000)
    @ConfigItem(keyName = "offRouteWarnDistance", name = "Off-route warning distance", position = 28, section = sectionSettings,
        description = "Tiles off route before a warning appears.")
    default int offRouteWarnDistance() { return 10; }

    @Range(min = -1, max = 50)
    @ConfigItem(keyName = "finishDistance", name = "Finish distance", position = 29, section = sectionSettings,
        description = "Walking steps from the target that count as arrival. Use 0 for the exact tile or -1 to disable.")
    default int reachedDistance() { return 5; }

    @Range(max = 30)
    @ConfigItem(keyName = "seaReachedDistance", name = "Sea finish distance", position = 29, section = sectionSettings,
        description = "Distance in tiles from a water destination where parking counts as arrival.")
    default int seaReachedDistance() { return 12; }

    @ConfigItem(hidden = true, keyName = "questHelperBannerDismissed", name = "Quest Helper banner dismissed",
        description = "Remember dismissal of the Quest Helper warning.")
    default boolean questHelperBannerDismissed() { return false; }

    @Range(max = 20000)
    @ConfigItem(keyName = "unreachableTargetDistanceThreshold", name = "Unreachable target distance", position = 30, section = sectionSettings,
        description = "Maximum distance in tiles for a finished path to count as reaching its target.")
    default int unreachableTargetDistance() { return 2; }

    @Units(value = Units.TICKS) @Range(min = 1, max = 30)
    @ConfigItem(keyName = "calculationCutoff", name = "Calculation cutoff", position = 33, section = sectionSettings,
        description = "Ticks without progress toward the target before a calculation stops")
    default int calculationCutoff() { return 5; }

    @ConfigItem(keyName = "showTransportInfo", name = "Show transport info", position = 34, section = sectionSettings,
        description = "Show which chat option or object to click for a transport")
    default boolean showTransportInfo() { return true; }

    @ConfigItem(keyName = "showBankPickupInfo", name = "Show transport hint at pickup", position = 35, section = sectionSettings,
        description = "At a bank stop, also show the transport hint for the item being collected.")
    default boolean showBankPickupInfo() { return false; }

    @ConfigItem(hidden = true, keyName = "usePoh", name = "Use my house for routes", description = "Allow routes through your house.")
    default boolean usePoh() { return true; }

    @ConfigItem(hidden = true, keyName = "usePohFairyRing", name = "Fairy ring", description = "Built in your house (85 Construction)")
    default boolean usePohFairyRing() { return true; }

    @ConfigItem(hidden = true, keyName = "usePohSpiritTree", name = "Spirit tree",
        description = "Built in your house (75 Construction, 83 Farming)")
    default boolean usePohSpiritTree() { return true; }

    @ConfigItem(hidden = true, keyName = "useTeleportationPortalsPoh", name = "Portals & nexus",
        description = "Portal chamber and portal nexus destinations in your house")
    default boolean useTeleportationPortalsPoh() { return true; }

    @ConfigItem(hidden = true, keyName = "pohJewelleryBoxTier", name = "Jewellery box",
        description = "Choose your installed tier. Each includes the tiers below it.")
    default JewelleryBoxTier pohJewelleryBoxTier() { return JewelleryBoxTier.ORNATE; }

    @ConfigItem(hidden = true, keyName = "usePohMountedItems", name = "Use mounted teleports",
        description = "Route through the selected mounts. Scan your house to update them.")
    default boolean usePohMountedItems() { return true; }

    @ConfigItem(hidden = true, keyName = "pohMountGlory", name = "Amulet of glory",
        description = "Travel to Edgeville, Karamja, Draynor or Al Kharid.")
    default boolean pohMountGlory() { return false; }

    @ConfigItem(hidden = true, keyName = "pohMountXerics", name = "Xeric's talisman",
        description = "Travel to Lookout, Glade, Inferno, Heart or Honour.")
    default boolean pohMountXerics() { return false; }

    @ConfigItem(hidden = true, keyName = "pohMountDigsite", name = "Digsite pendant",
        description = "Travel to the Digsite, Fossil Island or Lithkren.")
    default boolean pohMountDigsite() { return false; }

    @ConfigItem(hidden = true, keyName = "pohMountMythical", name = "Mythical cape", description = "Travel to the Myths' Guild.")
    default boolean pohMountMythical() { return false; }

    @ConfigItem(hidden = true, keyName = "usePohObelisk", name = "Wilderness obelisk",
        description = "Built in your house (80 Construction)")
    default boolean usePohObelisk() { return true; }

    @ConfigSection(name = "Travel method modifiers", position = 43, closedByDefault = true, description = METHOD_COST_HELP)
    String sectionThresholds = "sectionThresholds";

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costTransports", name = "Object transport modifier", position = 42, section = sectionThresholds,
        description = "Extra run tiles per stair, ladder or mapped door to account for the click.")
    default int costTransports() { return 2; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costAgilityShortcuts", name = "Agility shortcut modifier", position = 43, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costAgilityShortcuts() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costGrappleShortcuts", name = "Grapple shortcut modifier", position = 44, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costGrappleShortcuts() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costBoats", name = "Boat modifier", position = 45, section = sectionThresholds,
        description = METHOD_COST_DESCRIPTION + "a small boat")
    default int costBoats() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costCanoes", name = "Canoe modifier", position = 46, section = sectionThresholds, description = METHOD_COST_HELP)
    default int costCanoes() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costCharterShips", name = "Charter ship modifier", position = 47, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costCharterShips() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costShips", name = "Ship modifier", position = 48, section = sectionThresholds,
        description = METHOD_COST_DESCRIPTION + "a passenger ship")
    default int costShips() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(hidden = true, keyName = "costSailing", name = "Sailing modifier", description = METHOD_COST_DESCRIPTION + "your own boat")
    default int costSailing() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costFairyRings", name = "Fairy ring modifier", position = 49, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costFairyRings() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costGnomeGliders", name = "Gnome glider modifier", position = 50, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costGnomeGliders() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costHotAirBalloons", name = "Hot air balloon modifier", position = 51, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costHotAirBalloons() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costMagicCarpets", name = "Magic carpet modifier", position = 52, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costMagicCarpets() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costMagicMushtrees", name = "Magic mushtree modifier", position = 53, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costMagicMushtrees() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costMinecarts", name = "Minecart modifier", position = 54, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costMinecarts() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costMountainGuides", name = "Mountain guide modifier", position = 54, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costMountainGuides() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costQuetzals", name = "Quetzal modifier", position = 55, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costQuetzals() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costQuetzalWhistle", name = "Quetzal whistle modifier", position = 56, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costQuetzalWhistle() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costSpiritTrees", name = "Spirit tree modifier", position = 57, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costSpiritTrees() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costNonConsumableTeleportationItems", name = "Teleport item (reusable) modifier", position = 58, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costNonConsumableTeleportationItems() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costConsumableTeleportationItems", name = "Teleport item (consumable) modifier", position = 59, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costConsumableTeleportationItems() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costTeleportationBoxes", name = "Jewellery box modifier", position = 60, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costTeleportationBoxes() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costTeleportationLevers", name = "Teleport lever modifier", position = 61, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costTeleportationLevers() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costTeleportationPortals", name = "Teleport portal modifier", position = 62, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costTeleportationPortals() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costTeleportationSpells", name = "Teleport spell modifier", position = 63, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costTeleportationSpells() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costTeleportationMinigames", name = "Minigame teleport modifier", position = 64, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costTeleportationMinigames() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costWildernessObelisks", name = "Wilderness obelisk modifier", position = 65, section = sectionThresholds,
        description = METHOD_COST_HELP)
    default int costWildernessObelisks() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costSeasonalTransports", name = "Seasonal transport modifier", position = 66, section = sectionThresholds,
        description = METHOD_COST_DESCRIPTION + "a Leagues transport")
    default int costSeasonalTransports() { return 0; }

    @Range(min = -10000, max = 10000)
    @ConfigItem(keyName = "costBankPickup", name = "Bank pickup modifier", position = 67, section = sectionThresholds,
        description = "Extra run tiles per detour to withdraw a teleport item in + Bank.")
    default int costBankPickup() {
        // Non-zero unlike the travel methods: banking mid-route is a real interruption, so a small
        // friction cost avoids trivial detours that save only a tile or two.
        return gps.pathfinder.CostUnits.BANK_WITHDRAW;
    }

    @ConfigSection(name = "Display", position = 67, description = "The path on the world map, minimap and game tiles")
    String sectionDisplay = "sectionDisplay";

    @ConfigItem(keyName = "drawMap", name = "Draw path on world map", position = 68, section = sectionDisplay,
        description = "Draw the path on the world map")
    default boolean drawMap() { return true; }

    @ConfigItem(keyName = "drawMinimap", name = "Draw path on minimap", position = 69, section = sectionDisplay,
        description = "Draw the path on the minimap")
    default boolean drawMinimap() { return true; }

    @ConfigItem(keyName = "drawTiles", name = "Draw path on tiles", position = 70, section = sectionDisplay,
        description = "Draw the path on the game tiles")
    default boolean drawTiles() { return true; }

    @ConfigItem(keyName = "highlightRouteItem", name = "Highlight route items and destinations", position = 71, section = sectionDisplay,
        description = "Outline the next travel object, item, spell or menu destination. Items that must be worn are marked Equip.")
    default boolean highlightRouteItem() { return true; }

    @ConfigItem(keyName = "showTeleportPulse", name = "Teleport pulse", position = 72, section = sectionDisplay,
        description = "Pulse the tile where you use a teleport.")
    default boolean showTeleportPulse() { return true; }

    @ConfigItem(keyName = "showPathPulse", name = "Path pulse", position = 73, section = sectionDisplay,
        description = "Animate a pulse along the route on game tiles.")
    default boolean showPathPulse() { return true; }

    @ConfigItem(keyName = "showPathArrows", name = "Path arrows", position = 74, section = sectionDisplay,
        description = "Show the direction of travel on game tiles.")
    default boolean showPathArrows() { return true; }

    @ConfigItem(keyName = "showDirections", name = "Directions overlay", position = 75, section = sectionDisplay,
        description = "Show movable directions for the current route.")
    default boolean showDirections() { return true; }

    @Range(min = 1, max = 30)
    @ConfigItem(keyName = "directionsSteps", name = "Steps shown", position = 75, section = sectionDisplay,
        description = "Maximum directions to show before folding the rest into a count.")
    default int directionsSteps() { return 14; }

    @ConfigItem(keyName = "overrideOverlayTransparency", name = "Override RuneLite transparency", position = 76, section = sectionDisplay,
        description = "Apply the directions overlay transparency set below.")
    default boolean overrideOverlayTransparency() { return false; }

    @Range(min = 0, max = 100) @Units(Units.PERCENT)
    @ConfigItem(keyName = "overlayTransparency", name = "Overlay transparency", position = 77, section = sectionDisplay,
        description = "0% is solid and 100% is invisible. RuneLite uses about 40%.")
    default int overlayTransparency() { return 100; }

    @ConfigItem(keyName = "compactOverlay", name = "Compact overlay", position = 78, section = sectionDisplay,
        description = "Show only the steps. Hide the destination header and ETA.")
    default boolean compactOverlay() { return false; }

    @ConfigItem(keyName = "useCustomOverlayFont", name = "Custom overlay font", position = 78, section = sectionDisplay,
        description = "Apply the font selected below to route directions.")
    default boolean useCustomOverlayFont() { return false; }

    @ConfigItem(keyName = "overlayFont", name = "Overlay font", position = 78, section = sectionDisplay,
        description = "Choose the family, size and style. The current step stays bold.")
    default FontType overlayFont() { return FontType.REGULAR; }

    @ConfigItem(keyName = "arrivalAutoDismiss", name = "Auto-dismiss arrival", position = 79, section = sectionDisplay,
        description = "Hide the Arrived panel after a delay. Turn off to dismiss it by clicking.")
    default boolean arrivalAutoDismiss() { return true; }

    @Range(min = 1, max = 300) @Units(Units.SECONDS)
    @ConfigItem(keyName = "arrivalDismissSeconds", name = "Arrival dismiss delay", position = 80, section = sectionDisplay,
        description = "Seconds before the Arrived panel closes automatically.")
    default int arrivalDismissSeconds() { return 10; }

    @ConfigSection(name = "Colours", position = 72, description = "Path, text and overlay colours")
    String sectionColours = "sectionColours";

    @Alpha @ConfigItem(keyName = "colourPath", name = "Path", position = 73, section = sectionColours,
        description = "Path tiles on the world map, minimap and game scene")
    default Color colourPath() { return new Color(0x00FFFF); }

    @Alpha @ConfigItem(keyName = "colourPathSailing", name = "Sailing legs", position = 73, section = sectionColours,
        description = "World map sailing track. The default amber matches sea buoys.")
    default Color colourPathSailing() { return new Color(0xFFA000); }

    @Alpha @ConfigItem(keyName = "colourPathBlocked", name = "Blocked by door", position = 73, section = sectionColours,
        description = "The path beyond a door not yet seen open")
    default Color colourPathBlocked() { return new Color(0xE03E3E); }

    @Alpha @ConfigItem(keyName = "colourPathCalculating", name = "Calculating", position = 74, section = sectionColours,
        description = "Path during a search and unused targets after it.")
    default Color colourPathCalculating() { return new Color(0x0000FF); }

    @Alpha @ConfigItem(keyName = "colourPathUnreachable", name = "Unreachable", position = 75, section = sectionColours,
        description = "Path when the search cannot reach its target.")
    default Color colourPathUnreachable() { return new Color(0xC828F0); }

    @Alpha @ConfigItem(keyName = "colourText", name = "Text", position = 78, section = sectionColours,
        description = "Tile counter and fairy ring code text")
    default Color colourText() { return Color.WHITE; }

    @ConfigItem(keyName = "colourTeleportPulse", name = "Teleport pulse", position = 79, section = sectionColours,
        description = "The teleport pulse; defaults to the path colour")
    default Color colourTeleportPulse() { return new Color(0x00FFFF); }

    @ConfigItem(keyName = "colourOverlayAccent", name = "Overlay accent", position = 80, section = sectionColours,
        description = "Directions overlay accent: the active step, header pin, divider and ETA badge")
    default Color colourOverlayAccent() { return new Color(0x4C8BF5); }

    @ConfigItem(keyName = "colourRouteItem", name = "Next route highlight", position = 81, section = sectionColours,
        description = "Outline of the recommended item, spell or menu destination")
    default Color colourRouteItem() { return new Color(0xF2C14E); }

    @ConfigSection(name = "Hotkeys", position = 80, description = "Keyboard shortcuts")
    String sectionHotkeys = "sectionHotkeys";

    @ConfigItem(keyName = "clearPathHotkey", name = "Clear current path", position = 81, section = sectionHotkeys,
        description = "Clear the current path")
    default Keybind clearPathHotkey() { return Keybind.NOT_SET; }

    @ConfigItem(keyName = "focusSearchHotkey", name = "Focus search box", position = 82, section = sectionHotkeys,
        description = "Open the GPS panel and focus the destination search")
    default Keybind focusSearchHotkey() { return Keybind.NOT_SET; }

    @ConfigItem(keyName = "nearestBankHotkey", name = "Go to nearest bank", position = 83, section = sectionHotkeys,
        description = "The panel's Bank button: route to the nearest bank, then resume the replaced route")
    default Keybind nearestBankHotkey() { return Keybind.NOT_SET; }

    @ConfigItem(keyName = "nearestBankAndBackHotkey", name = "Go to nearest bank and back", position = 84, section = sectionHotkeys,
        description = "Visit a bank, return to this tile and resume the previous destination.")
    default Keybind nearestBankAndBackHotkey() { return Keybind.NOT_SET; }

    @ConfigSection(name = "Debug Options", position = 85, closedByDefault = true, description = "Diagnostics")
    String sectionDebug = "sectionDebug";

    @ConfigItem(keyName = "drawRecalculationRanges", name = "Draw off-route ranges", position = 87, section = sectionDebug,
        description = "Draw the off-route warning (amber) and recalculate (red) boundaries around the player")
    default boolean drawRecalculationRanges() { return false; }

    @ConfigItem(keyName = "postTransports", name = "Post transports", position = 88, section = sectionDebug,
        description = "Post the current path's transports as a PluginMessage event")
    default boolean postTransports() { return false; }

    @ConfigItem(keyName = "unreachableText", name = "", hidden = true,
        description = "Text on the player tile when the destination is unreachable")
    default String unreachableText() { return "Destination could not be reached"; }

}
