// SPDX-License-Identifier: GPL-3.0-only
package soc.web;

import static soc.game.SOCResourceConstants.ORE;
import static soc.game.SOCResourceConstants.UNKNOWN;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import soc.game.SOCGame;
import soc.message.SOCChoosePlayer;
import soc.message.SOCChoosePlayerRequest;
import soc.message.SOCGameState;
import soc.message.SOCJoinGameAuth;
import soc.message.SOCMessage;
import soc.message.SOCMoveRobber;
import soc.message.SOCRobberyResult;
import soc.message.SOCSetTurn;
import soc.message.SOCSitDown;
import soc.server.genericServer.StringConnection;
import soc.server.genericServer.StringServerSocket;

/** Verify robbery activity, choice, and privacy through browser seat snapshots. */
public final class WebSeatRobberyTest {
    private static final String ROOM = "RobberyTest";
    private static final String[] NAMES = {"Nora", "Casey", "Lee", "extrabot 7"};
    private static final boolean[] CHOICES = {false, true, false, true};

    public static void main(String[] args) throws Exception {
        StringServerSocket socket = new StringServerSocket("web-robbery-fixture");
        WebSeat[] clients = new WebSeat[NAMES.length];
        try {
            StringConnection[] peers = new StringConnection[NAMES.length];
            for (int seat = 0; seat < NAMES.length; ++seat) {
                FutureTask<StringConnection> accept = new FutureTask<>(() -> (StringConnection) socket.accept());
                Thread listener = new Thread(accept, "web-robbery-fixture-accept");
                listener.setDaemon(true);
                listener.start();
                clients[seat] = new WebSeat("web-robbery-fixture", ROOM, NAMES[seat], null);
                peers[seat] = accept.get(5, TimeUnit.SECONDS);
                read(peers[seat]); // client version
                receive(clients[seat], new SOCJoinGameAuth(ROOM));
                for (int i = 0; i < NAMES.length; ++i)
                    receive(clients[seat], new SOCSitDown(ROOM, NAMES[i], i, i == 3));
                receive(clients[seat], new SOCSetTurn(ROOM, 0));
            }

            SOCChoosePlayerRequest request = new SOCChoosePlayerRequest(ROOM, CHOICES, false);
            for (WebSeat client : clients) {
                receive(client, new SOCGameState(ROOM, SOCGame.PLACING_ROBBER));
                receive(client, request); // An early or stale choice is ignored.
                check(snapshot(client).get("victims") == null, "choice leaked during robber placement");
                receive(client, new SOCMoveRobber(ROOM, 0, 0x55));
                receive(client, new SOCGameState(ROOM, SOCGame.WAITING_FOR_ROB_CHOOSE_PLAYER));
                check(robberies(client).isEmpty(), "the move itself must not claim that anything was stolen");
                check(snapshot(client).get("victims") == null, "the state alone must not invent options");
                receive(client, request); // Deliberately copy also to bystanders to exercise the gateway check.
            }
            check("steal".equals(snapshot(clients[0]).get("phase")), "actor is not waiting for a victim");
            check(Arrays.equals((boolean[]) snapshot(clients[0]).get("victims"), CHOICES),
                    "actor did not get the two eligible victims in server-seat order");
            for (int seat = 1; seat < NAMES.length; ++seat)
                check(snapshot(clients[seat]).get("victims") == null, "the actor's choices leaked to another seat");
            rejectSteal(clients[1], 3);
            rejectSteal(clients[0], 2);
            clients[0].action(Map.of("action", "steal", "seat", "3"));
            SOCMessage answer = SOCMessage.toMsg(read(peers[0]));
            check(answer instanceof SOCChoosePlayer && ((SOCChoosePlayer) answer).getChoice() == 3,
                    "the selected victim did not reach the ordinary JSettlers protocol");

            for (int seat = 0; seat < NAMES.length; ++seat) {
                WebSeat client = clients[seat];
                client.getGame(ROOM).getPlayer(3).getResources().add(1, seat == 3 ? ORE : UNKNOWN);
                // Seat 2 deliberately receives typed input; its browser must still see a generic receipt.
                receive(client, new SOCRobberyResult(ROOM, 0, 3, seat == 1 ? UNKNOWN : ORE, true, 1, 0, 0));
                receive(client, new SOCGameState(ROOM, SOCGame.PLAY1));
                List<Map<?, ?>> feed = robberies(client);
                check(feed.size() == 1 && NAMES[0].equals(feed.get(0).get("who")), "exactly one named theft expected");
                boolean involved = seat == 0 || seat == 3;
                check(feed.get(0).get("text").equals("stole " + (involved ? "1 ore" : "1 card")
                        + " from " + VICTIM_DISPLAY + "."), "private/public theft text or victim alias incorrect");
                check(involved == Boolean.TRUE.equals(feed.get(0).get("involved")),
                        "the participant-only flag is missing or leaked");
                check(snapshot(client).get("victims") == null, "resolved prompt was left visible");
            }
            check(clients[0].getGame(ROOM).getPlayer(0).getResources().getAmount(ORE) == 1
                    && clients[3].getGame(ROOM).getPlayer(3).getResources().getAmount(ORE) == 0,
                    "the robbery packet did not update both participants' wallets");
            rejectSteal(clients[0], 3);

            for (int seat = 0; seat < NAMES.length; ++seat) {
                WebSeat client = clients[seat];
                // Automatic single-victim sequence. The server sends the transfer before the exit state.
                receive(client, new SOCGameState(ROOM, SOCGame.PLACING_ROBBER));
                receive(client, new SOCMoveRobber(ROOM, 0, 0x57));
                client.getGame(ROOM).getPlayer(3).getResources().add(1, seat == 3 ? ORE : UNKNOWN);
                receive(client, new SOCRobberyResult(ROOM, 0, 3, seat == 0 || seat == 3 ? ORE : UNKNOWN,
                        true, 1, 0, 0));
                receive(client, new SOCGameState(ROOM, SOCGame.ROLL_OR_CARD));
                check(robberies(client).size() == 2, "the single-victim move must not produce a second result");
                check(snapshot(client).get("victims") == null, "the single-victim move should not prompt");

                // Zero-victim sequence. Also covers the return to roll after a pre-roll Knight.
                receive(client, new SOCGameState(ROOM, SOCGame.PLACING_ROBBER));
                receive(client, new SOCMoveRobber(ROOM, 0, 0x59));
                receive(client, new SOCGameState(ROOM, SOCGame.ROLL_OR_CARD));
                List<Map<?, ?>> feed = robberies(client);
                check(feed.size() == 3 && "did not steal a card.".equals(feed.get(2).get("text")),
                        "zero-victim movement must explain why there was no payment");
                check((seat == 0) == Boolean.TRUE.equals(feed.get(2).get("involved")),
                        "only the mover should be notified of zero victims");
            }

            check("1 card".equals(WebSeat.stolenCards(
                    new SOCRobberyResult(ROOM, 0, 3, UNKNOWN, true, 1, 0, 0), 0, 4)),
                    "a participant with an unknown packet must never guess the resource");
            check(WebSeat.stolenCards(new SOCRobberyResult(ROOM, 1, 1, ORE, true, 1, 0, 0), 1, 4) == null,
                    "a malformed action with matching actor and victim is not a classic theft");
            System.out.println("Web robbery choice, single/zero victims, and four-seat receipt privacy passed");
        } finally {
            for (WebSeat client : clients) {
                if (client != null) client.close();
            }
            socket.close();
        }
    }

    private static String read(StringConnection peer) throws Exception {
        FutureTask<String> read = new FutureTask<>(peer::readNext);
        Thread reader = new Thread(read, "web-robbery-fixture-read");
        reader.setDaemon(true);
        reader.start();
        return read.get(5, TimeUnit.SECONDS);
    }

    private static void receive(WebSeat client, SOCMessage message) {
        SOCMessage wire = SOCMessage.toMsg(message.toCmd());
        check(wire != null, "message did not survive the production codec");
        client.treat(wire);
    }

    private static void rejectSteal(WebSeat client, int victim) throws Exception {
        try {
            client.action(Map.of("action", "steal", "seat", Integer.toString(victim)));
            throw new AssertionError("an unavailable victim was sent");
        } catch (IllegalArgumentException expected) {
            check("Choose a marked player.".equals(expected.getMessage()), "unexpected rejection reason");
        }
    }

    private static List<Map<?, ?>> robberies(WebSeat client) {
        List<?> feed = (List<?>) snapshot(client).get("activity");
        List<Map<?, ?>> robberies = new ArrayList<>();
        for (Object event : feed) {
            Map<?, ?> item = (Map<?, ?>) event;
            if ("robbery".equals(item.get("kind"))) robberies.add(item);
        }
        return robberies;
    }

    private static final String VICTIM_DISPLAY = "extrabot 7";

    private static Map<String, Object> snapshot(WebSeat client) {
        return client.snapshot(false, true, true);
    }

    private static void check(boolean condition, String problem) {
        if (!condition) throw new AssertionError(problem);
    }
}
