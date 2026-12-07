// SPDX-License-Identifier: GPL-3.0-only
package soc.robot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import soc.baseclient.ServerConnectInfo;
import soc.game.SOCGame;
import soc.game.SOCResourceConstants;
import soc.game.SOCResourceSet;
import soc.game.SOCTradeOffer;
import soc.message.SOCMakeOffer;
import soc.message.SOCMessage;
import soc.message.SOCRejectOffer;
import soc.message.SOCTabletopTrade;
import soc.util.CappedQueue;
import soc.util.SOCRobotParameters;

/** Exercise real stock brain wire methods with a deterministic negotiator and disconnected transport. */
public final class SOCTabletopRobotBrainTest
{
    private static final String ROOM = "Robot fixture";
    private static final SOCResourceSet ORE = cards(SOCResourceConstants.ORE, 1),
        WOOL = cards(SOCResourceConstants.SHEEP, 1), BRICK = cards(SOCResourceConstants.CLAY, 1);
    private static final SOCRobotParameters PARAMS = new SOCRobotParameters(0, 0, 0, 0, 0, 0, 0, 0, 1);

    private static class Recorder extends SOCRobotClient
    {
        final List<SOCMessage> sent = new ArrayList<>();

        Recorder()
        {
            super(new ServerConnectInfo("unused", ""), "stock", "");
        }

        @Override
        public synchronized boolean put(String wire)
        {
            sent.add(SOCMessage.toMsg(wire));
            return true;
        }

        SOCTabletopTrade last()
        {
            return (SOCTabletopTrade) sent.get(sent.size() - 1);
        }
    }

    private static SOCResourceSet cards(int resource, int quantity)
    {
        SOCResourceSet set = new SOCResourceSet();
        set.add(quantity, resource);
        return set;
    }

    private static SOCTabletopRobotBrain.MarketWake frame(long id, int owner, int seller, int next, String outcome,
            long chosen, SOCTabletopTrade.Reply reply)
    {
        SOCTabletopTrade message = SOCTabletopTrade.state(ROOM, id, owner, 1 << seller, next,
            outcome, chosen, ORE, WOOL, Collections.singletonList(reply));
        return new SOCTabletopRobotBrain.MarketWake((SOCTabletopTrade) SOCMessage.toMsg(message.toCmd()));
    }

    private static void check(boolean condition, String reason)
    {
        if (! condition) throw new AssertionError(reason);
    }

    public static void main(String[] args)
    {
        System.setProperty("jsettlers.tabletopPractice", "true");
        final SOCGame game = new SOCGame(ROOM);
        final SOCRobotClient factory = new SOCRobotClient(new ServerConnectInfo("unused", ""), "stock", "");
        check(factory.createBrain(PARAMS, game, new CappedQueue<>()).getClass() == SOCRobotBrain.class,
            "stock rules must create the normal robot");
        game.isPractice = true;
        game.addPlayer("stock", 0);
        game.addPlayer("other", 1);
        game.getPlayer(0).getResources().add(ORE);
        game.getPlayer(0).getResources().add(WOOL);
        game.getPlayer(0).getResources().add(BRICK);
        game.setCurrentPlayerNumber(0);
        game.setGameState(SOCGame.PLAY1);
        check(factory.createBrain(PARAMS, game, new CappedQueue<>()).getClass() == SOCTabletopRobotBrain.class,
            "local stock tabletop should use the stock-specific wire adapter");
        final Recorder client = new Recorder();
        check(client.createBrain(PARAMS, game, new CappedQueue<>()).getClass() == SOCRobotBrain.class,
            "do not replace the brain for external model subclasses");
        final SOCTabletopRobotBrain brain = new SOCTabletopRobotBrain(client, PARAMS, game, new CappedQueue<>());
        brain.setOurPlayerData();
        final SOCTradeOffer original = new SOCTradeOffer(ROOM, 0, new boolean[] {false, true, false, false}, ORE, WOOL);
        brain.negotiator = new SOCRobotNegotiator(brain)
        {
            @Override public SOCTradeOffer makeOffer(SOCBuildPlan plan) { return original; }
            @Override public int considerOffer2(SOCTradeOffer offer, int seat) { return ACCEPT_OFFER; }
        };
        final SOCTabletopTrade.Reply pending1 = new SOCTabletopTrade.Reply(1, "pending", 0,
            SOCResourceSet.EMPTY_SET, SOCResourceSet.EMPTY_SET);
        final SOCTabletopTrade.Reply price = new SOCTabletopTrade.Reply(1, "counter", 102, BRICK, WOOL);
        final SOCTabletopRobotBrain.MarketWake settled = frame(101, 0, 1, -1, "settled", 102, price);
        check(brain.makeOffer(null) && client.sent.get(0) instanceof SOCMakeOffer && brain.waitingForTradeResponse,
            "stock negotiator should submit the original");
        brain.handleMAKEOFFER(frame(101, 0, 1, 1, "open", 0, pending1));
        check(client.sent.size() == 1, "buyer must wait for outstanding replies");
        brain.handleMAKEOFFER(frame(101, 0, 1, 0, "open", 0, price));
        check("choose".equals(client.last().getAction()) && client.last().getGeneration() == 101
            && client.last().getChoiceId() == 102, "stock buyer must choose the exact revised ID");
        brain.handleTradeResponse(1, true);
        check(brain.waitingForTradeResponse, "generic stock cash must not clear a typed wait early");
        brain.handleMAKEOFFER(settled);
        check(!brain.waitingForTradeResponse, "real settlement must release stock buyer");
        brain.makeOffer(null);
        brain.handleMAKEOFFER(settled);
        check(brain.waitingForTradeResponse, "stale terminal must keep a newer identical submission");
        brain.handleREJECTOFFER(new SOCRejectOffer(ROOM, 0, SOCRejectOffer.REASON_CANNOT_MAKE_OFFER));
        check(!brain.waitingForTradeResponse, "typed rejection must release a failed new submission");

        game.setCurrentPlayerNumber(1);
        final SOCTabletopTrade.Reply pending0 = new SOCTabletopTrade.Reply(0, "pending", 0,
            SOCResourceSet.EMPTY_SET, SOCResourceSet.EMPTY_SET);
        final SOCTabletopRobotBrain.MarketWake seller = frame(103, 1, 0, 0, "open", 0, pending0);
        brain.handleMAKEOFFER(seller);
        final int length = client.sent.size();
        check("accept".equals(client.last().getAction()) && client.last().getGeneration() == 103,
            "stock seller must signal typed willingness rather than pay");
        brain.handleMAKEOFFER(seller);
        check(length == client.sent.size(), "stock seller replied a second time to the same generation");
        System.out.println("Stock tabletop robot typed seller, buyer, stale and stock-isolation checks passed");
    }
}
