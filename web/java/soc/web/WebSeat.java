// SPDX-License-Identifier: GPL-3.0-only
package soc.web;

import static soc.web.Json.object;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import soc.baseclient.SOCDisplaylessPlayerClient;
import soc.baseclient.ServerConnectInfo;
import soc.game.*;
import soc.message.*;
import soc.server.genericServer.StringServerSocket;
import soc.util.SOCFeatureSet;
import soc.util.Version;

/** Each browser seat uses its own ordinary JSettlers connection and receives only its own private messages. */
final class WebSeat extends SOCDisplaylessPlayerClient implements AutoCloseable {
    private static final int[] RESOURCES = {5, 1, 3, 4, 2}; // wood, brick, wool, grain, ore
    private static final int[] DEV_TYPES = {9, 1, 2, 3, 4, 5, 6, 7, 8};
    private static final String[] PIECE_NAMES = {"road", "settlement", "city"};
    private final String room;
    private final TradeConfirmation trades;
    private final ArrayDeque<Map<String, Object>> activity = new ArrayDeque<>();
    private final int[] rejectedAt = new int[4];
    private final int[] offerVersions = new int[4];
    private final int[] rolls = new int[13];
    private int messageId, offerSequence, discard, lastRoll;
    private int[] scores;
    private boolean[] victims;
    private boolean joined;
    private String error;
    private int errorId;
    private BoardView board;

    WebSeat(String socket, String room, String name, TradeConfirmation trades) throws IOException {
        super(new ServerConnectInfo(socket, null), false);
        this.room = room;
        this.trades = trades;
        nickname = name;
        sLocal = StringServerSocket.connectTo(socket);
        connected = true;
        reader = new Thread(this, "web-seat-" + room + "-" + name);
        reader.setDaemon(true);
        reader.start();
        put(SOCVersion.toCmd(Version.versionNumber(), Version.version(), Version.buildnum(),
                new SOCFeatureSet(false, false).getEncodedList(), "en_US"));
    }

    synchronized void enter(int seat) throws InterruptedException {
        put(new SOCJoinGame(nickname, "", "-", room).toCmd());
        await(() -> joined);
        sitDown(getGame(room), seat);
        await(() -> getGame(room).getPlayer(nickname) != null);
    }

    private void await(BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!ready.getAsBoolean() && error == null && connected) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        if (!ready.getAsBoolean())
            throw new IllegalArgumentException(error == null ? "JSettlers could not seat you. Try again." : error);
    }

    @Override
    public synchronized void treat(SOCMessage message) {
        super.treat(message);
        if (message instanceof SOCStatusMessage) {
            SOCStatusMessage status = (SOCStatusMessage) message;
            int code = status.getStatusValue();
            if (code != SOCStatusMessage.SV_OK && code != SOCStatusMessage.SV_OK_SET_NICKNAME)
                fail(status.getStatus());
        }
        if (message instanceof SOCMessageForGame && room.equals(((SOCMessageForGame) message).getGame())
                && getGame(room) != null)
            observe(message);
        notifyAll();
    }

    private void observe(SOCMessage message) {
        switch (message.getType()) {
            case SOCMessage.GAMEMEMBERS:
                joined = true;
                break;
            case SOCMessage.BOARDLAYOUT:
            case SOCMessage.BOARDLAYOUT2:
                if (getGame(room).getBoard().getRobberHex() > 0)
                    board = new BoardView(getGame(room).getBoard());
                break;
            case SOCMessage.DICERESULT:
                int dice = ((SOCDiceResult) message).getResult();
                if (dice > 0) {
                    lastRoll = dice;
                    rolls[dice]++;
                    log("dice", playerName(getGame(room).getCurrentPlayerNumber()), "rolled " + lastRoll);
                }
                break;
            case SOCMessage.DICERESULTRESOURCES:
                SOCDiceResultResources production = (SOCDiceResultResources) message;
                for (int i = 0; i < production.playerNum.size(); i++) {
                    log("production", playerName(production.playerNum.get(i)),
                            "received " + describeResources(production.playerRsrc.get(i)));
                }
                break;
            case SOCMessage.GAMESERVERTEXT:
                log("system", "", ((SOCGameServerText) message).getText());
                break;
            case SOCMessage.GAMETEXTMSG:
                SOCGameTextMsg chat = (SOCGameTextMsg) message;
                log("chat", chat.getNickname(), chat.getText());
                break;
            case SOCMessage.GAMESTATS:
                scores = ((SOCGameStats) message).getScores();
                break;
            case SOCMessage.DISCARDREQUEST:
                discard = ((SOCDiscardRequest) message).getNumberOfDiscards();
                break;
            case SOCMessage.DISCARD:
                SOCDiscard discarded = (SOCDiscard) message;
                SOCPlayer me = getGame(room).getPlayer(nickname);
                if (me != null && discarded.getPlayerNumber() == me.getPlayerNumber()) discard = 0;
                break;
            case SOCMessage.CHOOSEPLAYERREQUEST:
                victims = ((SOCChoosePlayerRequest) message).getChoices();
                break;
            case SOCMessage.MAKEOFFER:
                offerVersions[((SOCMakeOffer) message).getOffer().getFrom()] = ++offerSequence;
                break;
            case SOCMessage.REJECTOFFER:
                SOCRejectOffer reply = (SOCRejectOffer) message;
                if (reply.getReasonCode() == 0 && reply.getPlayerNumber() >= 0) {
                    rejectedAt[reply.getPlayerNumber()] = offerSequence;
                } else if (reply.getReasonCode() != 0) {
                    fail("That trade isn’t available anymore. Check the cards and try again.");
                }
                break;
            case SOCMessage.DECLINEPLAYERREQUEST:
                String reason = ((SOCDeclinePlayerRequest) message).reasonText;
                fail(reason == null ? "That move isn’t available. Check the current turn." : reason);
                break;
            default:
                break;
        }
        int state = getGame(room).getGameState();
        if (state != SOCGame.WAITING_FOR_DISCARDS && state != SOCGame.ROLL_OR_CARD) discard = 0;
        if (state != SOCGame.WAITING_FOR_ROB_CHOOSE_PLAYER && state != SOCGame.PLACING_ROBBER) victims = null;
    }

    String playerName(int seat) {
        if (seat < 0) return "";
        String name = getGame(room).getPlayer(seat).getName();
        return name == null ? "" : name;
    }

    private void log(String kind, String who, String text) {
        activity.add(object("id", ++messageId, "kind", kind, "who", who, "text", text));
        if (activity.size() > 100) activity.remove();
    }

    private void fail(String message) {
        error = message;
        errorId++;
    }

    synchronized Map<String, Object> snapshot(boolean host, boolean practice, boolean startRequested) {
        SOCGame game = getGame(room);
        SOCPlayer me = game.getPlayer(nickname);
        check(connected && me != null, "Your seat is disconnected.");
        int seat = me.getPlayerNumber(), turn = game.getCurrentPlayerNumber(), state = game.getGameState();
        String phase = phase(game, me);
        List<Map<String, Object>> players = new ArrayList<>();
        for (SOCPlayer player : game.getPlayers()) {
            int number = player.getPlayerNumber();
            if (game.isSeatVacant(number)) continue;
            players.add(object("seat", number, "name", player.getName(), "bot", player.isRobot(),
                    "points", scores != null ? scores[number] : number == seat ? player.getTotalVP() : player.getPublicVP(),
                    "cards", player.getResources().getTotal(), "development", player.getInventory().getTotal(),
                    "knights", player.getNumKnights(), "roads", player.getLongestRoadLength(),
                    "longest", game.getPlayerWithLongestRoad() == player, "army", game.getPlayerWithLargestArmy() == player));
        }
        List<Map<String, Object>> cards = new ArrayList<>();
        for (int type : DEV_TYPES) {
            int total = me.getInventory().getAmount(type);
            if (total > 0) cards.add(object("type", type, "total", total, "play", canPlay(game, seat, type)));
        }
        Map<String, Object> targets = new HashMap<>();
        if (board != null) {
            for (String type : PIECE_NAMES)
                if (canPlace(game, me, type)) targets.put(type, positions(game, me, type));
            if ("robber".equals(phase)) targets.put("robber", positions(game, me, "robber"));
        }
        List<Map<String, Object>> offers = new ArrayList<>();
        if (state == SOCGame.PLAY1) {
            for (SOCPlayer player : game.getPlayers()) {
                SOCTradeOffer offer = player.getCurrentOffer();
                if (offer != null && (offer.getFrom() == seat || offer.getTo()[seat]))
                    offers.add(offerView(game, me, offer));
            }
        }
        int winner = -1;
        if (scores != null) {
            winner = turn;
            for (int i = 0; i < scores.length; i++)
                if (winner < 0 || scores[i] > scores[winner]) winner = i;
        }
        return object("room", room, "seat", seat, "turn", turn, "round", game.getRoundCount(),
                "phase", phase, "players", players, "host", host, "practice", practice,
                "starting", startRequested || state == SOCGame.READY, "winner", winner, "roll", lastRoll,
                "hand", amounts(me.getResources()), "cards", cards, "deck", game.getNumDevCards(),
                "rates", Arrays.stream(RESOURCES).map(resource -> rate(me, resource)).toArray(),
                "supply", new int[] {me.getNumPieces(0), me.getNumPieces(1), me.getNumPieces(2)},
                "canBuy", "play".equals(phase) && game.couldBuyDevCard(seat),
                "targets", targets, "offers", offers, "discard", discard, "victims", victims,
                "board", board == null ? null : board.geometry(),
                "robber", game.getBoard().getRobberHex(), "pieces", BoardView.pieces(game),
                "rollCounts", rolls.clone(), "activity", new ArrayList<>(activity), "error", error, "errorId", errorId);
    }

    private Map<String, Object> offerView(SOCGame game, SOCPlayer me, SOCTradeOffer offer) {
        int from = offer.getFrom();
        int seat = me.getPlayerNumber();
        int id = offerVersions[from];
        List<TradeConfirmation.Reply> replies = trades.replies(room).stream()
                .filter(reply -> reply.proposer == from && reply.turn == game.getTurnCount()
                        && offer.getGiveSet().equals(reply.offer.getGiveSet())
                        && offer.getGetSet().equals(reply.offer.getGetSet())
                        && Arrays.equals(offer.getTo(), reply.offer.getTo()))
                .collect(Collectors.toList());
        List<Map<String, Object>> choices = replies.stream()
                .filter(reply -> from == seat)
                .map(reply -> object("id", reply.id, "seat", reply.partner))
                .collect(Collectors.toList());
        return object("id", id, "from", from, "to", offer.getTo(), "give", amounts(offer.getGiveSet()),
                "get", amounts(offer.getGetSet()), "choices", choices,
                "accepted", replies.stream().anyMatch(reply -> reply.partner == seat),
                "declined", rejectedAt[seat] >= id && id > 0,
                "declines", Arrays.stream(rejectedAt).mapToObj(value -> value >= id && id > 0).toArray(),
                "requiresConfirmation", trades.requiresConfirmation(room, playerName(from)),
                "affordable", me.getResources().contains(offer.getGetSet()));
    }

    private String phase(SOCGame game, SOCPlayer me) {
        int state = game.getGameState();
        if (state >= SOCGame.OVER) return "over";
        if (state < SOCGame.START1A) return "lobby";
        if (state == SOCGame.WAITING_FOR_DISCARDS && discard > 0) return "discard";
        if (game.getCurrentPlayerNumber() != me.getPlayerNumber()) return "waiting";
        switch (state) {
            case SOCGame.START1A: case SOCGame.START2A: return "initial-settlement";
            case SOCGame.START1B: case SOCGame.START2B: return "initial-road";
            case SOCGame.ROLL_OR_CARD: return "roll";
            case SOCGame.PLAY1: return "play";
            case SOCGame.PLACING_ROAD: return "place-road";
            case SOCGame.PLACING_FREE_ROAD1: case SOCGame.PLACING_FREE_ROAD2: return "free-road";
            case SOCGame.PLACING_SETTLEMENT: return "place-settlement";
            case SOCGame.PLACING_CITY: return "place-city";
            case SOCGame.PLACING_ROBBER: return "robber";
            case SOCGame.WAITING_FOR_ROB_CHOOSE_PLAYER: return "steal";
            case SOCGame.WAITING_FOR_DISCOVERY: return "plenty";
            case SOCGame.WAITING_FOR_MONOPOLY: return "monopoly";
            default: return "waiting";
        }
    }

    private boolean canPlace(SOCGame game, SOCPlayer me, String type) {
        String phase = phase(game, me);
        int seat = me.getPlayerNumber();
        switch (type) {
            case "road": return "initial-road".equals(phase) || "free-road".equals(phase)
                    || "place-road".equals(phase) || ("play".equals(phase) && game.couldBuildRoad(seat));
            case "settlement": return "initial-settlement".equals(phase) || "place-settlement".equals(phase)
                    || ("play".equals(phase) && game.couldBuildSettlement(seat));
            case "city": return "place-city".equals(phase) || ("play".equals(phase) && game.couldBuildCity(seat));
            default: return false;
        }
    }

    private int[] positions(SOCGame game, SOCPlayer me, String type) {
        switch (type) {
            case "road":
                return Arrays.stream(board.edges()).filter(edge -> me.isPotentialRoad(edge)
                        && (!"initial-road".equals(phase(game, me)) || game.getBoard().getAdjacentNodesToEdge(edge)
                        .contains(me.getLastSettlementCoord()))).toArray();
            case "settlement": return Arrays.stream(board.nodes()).filter(me::canPlaceSettlement).toArray();
            case "city": return Arrays.stream(board.nodes()).filter(me::isPotentialCity).toArray();
            case "robber": return Arrays.stream(board.land())
                    .filter(hex -> game.canMoveRobber(me.getPlayerNumber(), hex)).toArray();
            default: throw new IllegalArgumentException("Unknown placement.");
        }
    }

    private static boolean canPlay(SOCGame game, int seat, int card) {
        switch (card) {
            case SOCDevCardConstants.KNIGHT: return game.canPlayKnight(seat);
            case SOCDevCardConstants.ROADS: return game.canPlayRoadBuilding(seat);
            case SOCDevCardConstants.DISC: return game.canPlayDiscovery(seat);
            case SOCDevCardConstants.MONO: return game.canPlayMonopoly(seat);
            default: return false;
        }
    }

    synchronized void action(Map<String, String> input) throws Exception {
        SOCGame game = getGame(room);
        SOCPlayer me = game.getPlayer(nickname);
        check(connected && me != null, "Your seat is disconnected.");
        int seat = me.getPlayerNumber();
        String phase = phase(game, me);
        String action = input.getOrDefault("action", "");
        switch (action) {
            case "roll":
                check(game.canRollDice(seat), "You can’t roll right now.");
                rollDice(game);
                break;
            case "end":
                check(game.canEndTurn(seat), "Finish your current move first.");
                endTurn(game);
                break;
            case "place":
                place(game, me, input.get("type"), number(input, "coord"));
                break;
            case "cancel":
                int piece = Arrays.asList(PIECE_NAMES).indexOf(input.get("type"));
                check(piece >= 0 && game.getCurrentPlayerNumber() == seat && game.canCancelBuildPiece(piece),
                        "Nothing to cancel.");
                cancelBuildRequest(game, piece);
                break;
            case "robber":
                int hex = number(input, "coord");
                check("robber".equals(phase) && Arrays.stream(positions(game, me, "robber"))
                        .anyMatch(value -> value == hex), "Choose a different land tile.");
                moveRobber(game, me, hex);
                break;
            case "steal":
                int victim = number(input, "seat");
                check("steal".equals(phase) && victims != null && victim >= 0 && victim < victims.length
                        && victims[victim], "Choose a marked player.");
                choosePlayer(game, victim);
                break;
            case "discard":
                SOCResourceSet discardSet = resources(input.get("give"));
                check("discard".equals(phase) && discardSet.getTotal() == discard
                        && me.getResources().contains(discardSet), "Select exactly " + discard + " cards to discard.");
                discard(game, discardSet);
                break;
            case "buy":
                check("play".equals(phase) && game.couldBuyDevCard(seat), "You can’t buy a development card yet.");
                buyDevCard(game);
                break;
            case "card":
                int card = number(input, "type");
                check(canPlay(game, seat, card), "You can’t play that card now.");
                playDevCard(game, card);
                break;
            case "plenty":
                SOCResourceSet pick = resources(input.get("get"));
                check("plenty".equals(phase) && pick.getTotal() == 2, "Choose two resources.");
                pickResources(game, pick);
                break;
            case "monopoly":
                int resource = number(input, "type");
                check("monopoly".equals(phase) && resource >= 0 && resource < RESOURCES.length, "Choose a resource.");
                pickResourceType(game, RESOURCES[resource]);
                break;
            case "bank":
                SOCResourceSet give = resources(input.get("give"));
                SOCResourceSet get = resources(input.get("get"));
                check("play".equals(phase) && get.getTotal() == 1 && game.canMakeBankTrade(give, get)
                        && distinct(give, get), "Check your cards and the trade rate.");
                bankTrade(game, give, get);
                break;
            case "offer":
                offer(game, me, input);
                break;
            case "accept": case "reject":
                respond(game, me, input, "accept".equals(action));
                break;
            case "confirm":
                trades.confirm(room, nickname, Long.parseLong(input.getOrDefault("id", "0")));
                break;
            case "withdraw":
                check(me.getCurrentOffer() != null, "There’s no offer to withdraw.");
                clearOffer(game);
                break;
            case "chat":
                String text = input.getOrDefault("text", "").strip();
                check(!text.isEmpty() && text.length() <= 240 && SOCMessage.isSingleLineAndSafe(text, true)
                        && !text.startsWith("*"), "Enter one line of chat, up to 240 characters.");
                sendText(game, text);
                break;
            default: throw new IllegalArgumentException("Unknown action.");
        }
    }

    private void place(SOCGame game, SOCPlayer me, String type, int coordinate) {
        check(board != null && type != null && canPlace(game, me, type)
                && Arrays.stream(positions(game, me, type)).anyMatch(value -> value == coordinate),
                "Choose a highlighted building spot.");
        SOCPlayingPiece piece;
        switch (type) {
            case "road": piece = new SOCRoad(me, coordinate, null); break;
            case "settlement": piece = new SOCSettlement(me, coordinate, null); break;
            case "city": piece = new SOCCity(me, coordinate, null); break;
            default: throw new IllegalArgumentException("Unknown building.");
        }
        putPiece(game, piece);
    }

    private void offer(SOCGame game, SOCPlayer me, Map<String, String> input) {
        int seat = me.getPlayerNumber();
        int turn = game.getCurrentPlayerNumber();
        SOCResourceSet give = resources(input.get("give"));
        SOCResourceSet get = resources(input.get("get"));
        check(game.getGameState() == SOCGame.PLAY1 && give.getTotal() > 0 && get.getTotal() > 0
                && me.getResources().contains(give) && distinct(give, get), "Choose the cards you give and receive.");
        int mask = number(input, "to");
        boolean[] to = new boolean[game.maxPlayers];
        boolean hasPartner = false;
        for (int i = 0; i < to.length; i++) {
            to[i] = i != seat && !game.isSeatVacant(i) && (mask & (1 << i)) != 0 && (turn == seat || turn == i);
            hasPartner |= to[i];
        }
        check(hasPartner, "Choose at least one trading partner.");
        offerTrade(game, new SOCTradeOffer(room, seat, to, give, get));
    }

    private void respond(SOCGame game, SOCPlayer me, Map<String, String> input, boolean accept) throws Exception {
        int from = number(input, "from");
        int seat = me.getPlayerNumber();
        check(game.getGameState() == SOCGame.PLAY1 && from >= 0 && from < game.maxPlayers && from != seat,
                "That offer is no longer open.");
        SOCTradeOffer offer = game.getPlayer(from).getCurrentOffer();
        check(offer != null && offer.getTo()[seat] && offerVersions[from] == number(input, "id"),
                "That offer has changed. Review the new terms.");
        if (accept) {
            check(me.getResources().contains(offer.getGetSet()), "You don’t have the requested cards.");
            trades.accept(room, nickname, offer);
        } else {
            rejectOffer(game);
        }
    }

    private static boolean distinct(SOCResourceSet give, SOCResourceSet get) {
        return Arrays.stream(RESOURCES).noneMatch(type -> give.getAmount(type) > 0 && get.getAmount(type) > 0);
    }

    private static SOCResourceSet resources(String field) {
        check(field != null, "Choose resources.");
        String[] counts = field.split(",", -1);
        check(counts.length == RESOURCES.length, "Invalid resource selection.");
        SOCResourceSet set = new SOCResourceSet();
        for (int i = 0; i < counts.length; i++) {
            int amount = Integer.parseInt(counts[i]);
            check(amount >= 0 && amount <= 100, "Invalid resource amount.");
            set.setAmount(amount, RESOURCES[i]);
        }
        return set;
    }

    private static String describeResources(SOCResourceSet resources) {
        String[] names = {"wood", "brick", "wool", "grain", "ore"};
        List<String> gains = new ArrayList<>();
        int[] counts = amounts(resources);
        for (int i = 0; i < counts.length; i++)
            if (counts[i] > 0) gains.add(counts[i] + " " + names[i]);
        return String.join(", ", gains);
    }

    private static int[] amounts(SOCResourceSet resources) {
        return Arrays.stream(RESOURCES).map(resources::getAmount).toArray();
    }

    private static int rate(SOCPlayer player, int resource) {
        if (player.getPortFlag(resource)) return 2;
        return player.getPortFlag(SOCBoard.MISC_PORT) ? 3 : 4;
    }

    static int number(Map<String, String> params, String key) {
        return Integer.parseInt(params.getOrDefault(key, ""));
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    synchronized void begin() {
        startGame(getGame(room));
    }

    @Override
    public synchronized void close() {
        if (getGame(room) != null && connected) leaveGame(room);
        connected = false;
        sLocal.disconnect();
    }
}
