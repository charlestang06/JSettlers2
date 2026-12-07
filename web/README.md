# JSettlers Web

A GPLv3 browser UI for the classic four-seat JSettlers game. The island, hand,
and actions share one view. Choose **Offer trade** at the lower left, pick the
cards to give and receive, then choose **Send offer**. Incoming offers and
responses appear at the upper right. You can accept, decline or withdraw there.
The client shows your resource counts by type and each opponent’s total. It
also shows the current player, points, development cards, and awards.

After moving the robber, choose whom to rob if several opponents beside the tile
hold resource cards. A sole eligible opponent gives up one random card
automatically. **Activity** shows the resource to both players involved and
records the theft for the rest of the table.

## Run

With JDK 11 or newer installed, run the standalone launcher from this directory.

```sh
./play.sh
```

It uses the official JSettlers2 2.6.10 JAR and starts three stock robots. The
first launch downloads the JAR and checks its SHA-256. Set `JSETTLERS_JAR` to
reuse a local copy. Open http://127.0.0.1:8765/, enter your name, and choose
**Play vs bots**. Use **Create room** and **Join room** for multiple people on
the same server. Any empty seats at game start are filled by bots.

Set `JSETTLERS_WEB_PORT` to change the port and `JSETTLERS_WEB_OPEN=false` to
skip opening a browser. By default the web server listens on loopback. For a
trusted LAN table, set `JSETTLERS_WEB_BIND` to the host’s LAN IP and share the
invite link. Games and seats are held in memory. A tab can reload and resume
its seat while the server is running.

## Bots and trades

With Python 3.9 or newer and Git installed, run `./play.sh --tabletop` to
host a four-seat table using the patched referee.
The bank has 19 cards of each resource and the browser displays its remaining
stock. Invited sellers can accept, decline, or name a counteroffer. The turn
owner chooses which price to pay after replies arrive and can withdraw an open
offer. The referee allows another proposal on the same turn after settlement or
withdrawal. Friends can join a tabletop room through its invite link.

The Java gateway connects each browser seat to JSettlers’ standard practice
transport. JSettlers owns the board, cards, turns, legal moves, and trades.
To load a third-party `SOCRobotClient`, give the JVM its classpath and JSettlers’
usual bot configuration.

```sh
JSETTLERS_EXTRA_CLASSPATH=/path/to/bot-classes-or-jar \
JSETTLERS_BOTS=3,example.MyBotClient \
./play.sh
```

In standard mode an offer from a browser player is sent as a regular JSettlers offer. An
acceptance registers a response; the proposer picks whom to confirm. JSettlers
rechecks the trade under its game rules and sends the normal completed-trade
message when the cards move. Offers made by native bots use JSettlers’ usual
one-step acceptance so existing bot code keeps working.

## Check the integration

With the standalone server running, run the smoke check from this directory.

```sh
python3 test/smoke.py http://127.0.0.1:8765
```

It opens a temporary four-player room and exercises opening placements, hand
visibility, legal edge geometry, and trade confirmation through the live server.

With Chrome and the Python Playwright package installed, start the server with
`--tabletop` and exercise the trade tray from four independent browser seats.

```sh
python3 test/tabletop_browser.py http://127.0.0.1:8765
```

The test plays the opening and checks that accepting, countering, withdrawing
and paying the chosen price produce the expected hands. It also checks how the
controls handle depleted bank stock using a fixed client state.

To check robber victim selection and compare each seat’s Activity entry with
the cards that changed hands, run the four-seat robber check on a test server.

```sh
python3 test/robber_browser.py http://127.0.0.1:8765
```

The visual reference was [Colonist’s gameplay and trade flow](https://blog.colonist.io/improving-the-colonist-trade-system/).
The island art, pieces, and controls are drawn by this client.
