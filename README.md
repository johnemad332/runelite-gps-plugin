# GPS

Turn-by-turn navigation for Gielinor. Set a destination and GPS draws the fastest route, lists the steps to follow, tracks your progress live with an ETA, and tells you when you've arrived — plus alternative routes using different teleports, so you can pick the one that suits what you actually carry.

![GPS directions](docs/screenshots/gps-directions.png)

Built on [Shortest Path](https://github.com/Skretzo/shortest-path): the classic shortest-path behaviour is all still here, with a navigation layer and an alternative-routes explorer on top.

## Features

- **Turn-by-turn directions** — a movable overlay lists the route as steps: walking legs, doors to open, and the transports to use (teleports, boats, minecarts, balloons, gnome gliders, and more), with bank detours spelling out what to withdraw and counted in the ETA. The overlay shows your destination and live ETA above the steps. The ETA updates during travel, including rides on carpets, canoes and gliders.
- **Alternative routes.** Under **From here**, GPS marks the quickest route **Fastest**. When your preferences favor a slower route it says **Recommended**. The first two usable choices are visible. Expand **More routes from here** for the rest. Equivalent spell and tablet routes share one card, including bank stops and onward steps. Choosing a **From here** route highlights its card in place and updates your map and HUD.
- **Travel methods catalog** — every method, categorised and searchable, with per-method include/exclude toggles that persist and availability markers that say exactly what's missing ("Requires 40 Firemaking", "Missing item: Willow logs", in your bank, quest not done). Seasonal (Leagues) methods are listed but disabled by default.
- **Travel options** — one panel section for the facts GPS can't read off the map, so routes match what you can actually use: your **house** contents (checked on recognized visits, including upgrades, with manual overrides preserved), a **wilderness** avoid/allow toggle, your **bank** (remembered between sessions), balloon **Log storage** (tracked from chat so flights can be paid from storage), and which farmable **spirit trees** you've grown (read from the travel menu). A host's furniture is used only for the current visit. If you start GPS inside a house and it cannot tell whose it is, choose **My house** or **Host house** once for that visit. The section sits below the route list. GPS remembers whether you closed the main heading and starts its subsections closed each time you open the sidebar.
- **Inventory and + Bank.** Inventory considers carried or equipped supplies, accessible travel networks and house furniture. **+ Bank** also considers the time to reach a bank, collect supplies and continue. New profiles start in **+ Bank** with **If already packed** open. It shows up to two owned options, with pickup time excluded. Expand **More packed routes** for additional estimates. **Include items and unlocks I'm missing** starts unchecked and lists those options directly below it when checked. On a shared packed teleport card, choose **Tablet** or **Spell**. **Route via bank** uses the supplies for your chosen method. GPS remembers your planning settings.
- **Destination search** — type a place, dungeon or minigame — or plain **coordinates** like `3221, 3218` — and pick a result; or use **Find nearest…** for the closest bank, altar, anvil, fairy ring and more, including **Bank and return here**, which compares the time to reach a bank and return to your starting tile. A refresh keeps that tile as the return destination. On a usable round trip, GPS budgets coin fares, balloon logs, tablets, jewellery charges and spell runes across both legs and lists the quantity to withdraw. It also tracks the separate Home and minigame teleport cooldowns. Save up to 100 **favourites** (♥) and recall them by name. Reusing a name updates its location.
- **Teleport menu highlights** — Open the Master Scroll Book on a route that calls for it to see the charged destination outlined. GPS also highlights the recommended entry in the portal nexus, POH jewellery box, spirit tree menu and fairy-ring log.
- **Setup warnings** — select the directions button to visit your house portal, the Grand Exchange spirit tree, a balloon station, or a bank. GPS resumes your previous destination when you reach the stop. After your first balloon station visit, the reminder moves to **Travel options → Hot air balloons**. Check the crate to see exact counts. **No logs** means all five stacks are empty. You can still route to a station from that row. After GPS sees a character’s full bank, **Remember between sessions** lets it use those items after a restart. Opening the bank refreshes the saved contents.
- **Integration** — picks up destinations set by [Quest Helper](https://github.com/Zoinkwiz/quest-helper) and any plugin using the `gps` plugin-message API (the legacy `shortestpath` namespace is accepted too, so existing integrations keep working unchanged).

![Alternative routes panel](docs/screenshots/panel.png)

## Getting started

1. Set a destination: **right click** a spot on the world map, or **shift + right click** a tile in the scene — or search for a place (or coordinates) in the panel, or let Quest Helper set one.
2. Follow the directions overlay; drag it wherever you like.
3. For alternatives, open the side panel (blue pin icon) and click a route to travel it instead.

## Feedback & community

Join the **[Discord](https://discord.gg/7VAbrPsUzT)**, or choose **☰ → Report an issue** in the GPS sidebar. It opens GitHub and shows your route details for you to copy into the issue.

## Credits

GPS is built on **[Shortest Path](https://github.com/Skretzo/shortest-path)** by Runemoro, Skretzo, FIrgolitsch, wvanderp and contributors, used under the BSD 2-Clause licence. The pathfinding engine, collision data and transport data come from that project; GPS adds the turn-by-turn navigation (directions, progress, ETA, arrival), the alternative-routes explorer, the travel-methods catalog with availability modes, the travel-options declarations (house, balloon and spirit-tree auto-detection), the destination search with coordinates and favourites, the door registry and hints, and the route rendering (arrow line, flowing glow, pulses and markers).

## License

BSD 2-Clause — see [LICENSE](LICENSE).
