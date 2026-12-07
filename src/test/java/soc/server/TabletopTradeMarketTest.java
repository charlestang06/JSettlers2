// SPDX-License-Identifier: GPL-3.0-or-later
package soc.server;

import java.util.List;
import soc.game.SOCGame;
import soc.game.SOCPlayer;
import soc.game.SOCResourceConstants;
import soc.game.SOCResourceSet;
import soc.game.SOCTradeOffer;
import soc.message.SOCMessage;
import soc.message.SOCTabletopTrade;

/** Local Practice wire and settlement fixture. Run with java -ea soc.server.TabletopTradeMarketTest. */
public final class TabletopTradeMarketTest
{
    private static final String PROPERTY = "jsettlers.tabletopPractice";
    private static final int OWNER = 2;
    private static final String GAME = "tabletop market";
    private static final SOCResourceSet ORE = new SOCResourceSet(0, 1, 0, 0, 0, 0);
    private static final SOCResourceSet WOOD = new SOCResourceSet(0, 0, 0, 0, 1, 0);
    private static final SOCResourceSet WOOD_TWO = new SOCResourceSet(0, 0, 0, 0, 2, 0);

    private static void check(boolean passed, String description)
    {
        if (!passed)
            throw new AssertionError(description);
    }

    private static SOCGame game(boolean practice)
    {
        SOCGame game = new SOCGame(GAME);
        game.isPractice = practice;
        game.initAtServer();
        for (int i = 0; i < 4; ++i)
        {
            game.addPlayer("seat " + i, i);
            game.getPlayer(i).getResources().add(i == OWNER ? ORE : WOOD_TWO);
        }
        game.setCurrentPlayerNumber(OWNER);
        game.setGameState(SOCGame.PLAY1);
        return game;
    }

    private static SOCTradeOffer offer()
    {
        return new SOCTradeOffer(GAME, OWNER, new boolean[] {true, true, false, true}, ORE, WOOD);
    }

    private static TabletopTradeMarket start(SOCGame game)
    {
        return TabletopTradeMarket.start(game, game.getPlayer(OWNER), offer());
    }

    private static void noExchange(SOCGame game)
    {
        for (int seat = 0; seat < 4; ++seat)
            check(game.getPlayer(seat).getResources().equals(seat == OWNER ? ORE : WOOD_TWO),
                "No money should move before settlement");
    }

    private static void settled(boolean chooseCounter) throws Exception
    {
        SOCGame game = game(true);
        game.takeMonitor();
        try
        {
            TabletopTradeMarket market = start(game);
            check(market != null, "Start in current four-seat local Practice");
            final long generation = market.generation();
            SOCTabletopTrade open = TabletopTradeMarket.snapshot(game);
            check(open.getNextSeat() == 3 && open.getAudienceMask() == 11, "Wrapped clockwise order and audience");
            check(start(game) == null, "Cannot silently replace an open original");
            check(TabletopTradeMarket.forRequest(game, SOCTabletopTrade.cancel(GAME, generation + 1)) == null,
                "Wrong generation must fail before changing cash or quotes");

            SOCTabletopTrade counter = SOCTabletopTrade.counter(GAME, generation, WOOD_TWO, ORE);
            check(market.reply(game, 0, (SOCTabletopTrade) SOCMessage.toMsg(counter.toCmd())), "Counter may arrive early");
            check(open == TabletopTradeMarket.snapshot(game), "Early counter must remain unobservable");
            check(game.getPlayer(0).getCurrentOffer() == null, "Buffered revision must not be payable yet");
            check(!market.reply(game, 0, counter), "Separate seller reply cannot replace its first price");
            SOCTabletopTrade accept = SOCTabletopTrade.accept(GAME, generation);
            check(!market.reply(game, OWNER, accept), "Owner cannot masquerade as a seller");
            check(market.reply(game, 3, accept), "First clockwise seller can accept without settling");
            check(market.update().getNextSeat() == 1, "Releases now contiguously available counter");
            check(market.choice(game, OWNER, market.update().getReplies().get(0).getId()) == null,
                "Owner must wait for all addressed replies");
            check(market.reply(game, 1, SOCTabletopTrade.decline(GAME, generation)), "Final seller declines");
            noExchange(game);

            List<SOCTabletopTrade.Reply> replies = market.update().getReplies();
            check(market.update().getNextSeat() == OWNER, "Owner gets final say");
            check(replies.get(0).getKind().equals("willing") && replies.get(0).getSeat() == 3, "Original is still live");
            check(replies.get(1).getKind().equals("counter") && replies.get(1).getSeat() == 0, "Revision is also live");
            check(replies.get(1).getGive().equals(ORE) && replies.get(1).getGet().equals(WOOD_TWO),
                "Snapshot terms are normalized to owner direction");
            SOCTabletopTrade priced = (SOCTabletopTrade) SOCMessage.toMsg(market.update().toCmd());
            check(priced.toCmd().equals(market.update().toCmd()), "All public fields survive wire round trip");
            check(SOCMessage.parseMsgStr(priced.toString()).toCmd().equals(priced.toCmd()), "Game log round trip");
            priced.getReplies().get(1).getGet().clear();
            check(priced.getReplies().get(1).getGet().equals(WOOD_TWO), "Snapshot cannot mutate authoritative terms");

            final long winner = replies.get(chooseCounter ? 1 : 0).getId();
            check(market.choice(game, 3, winner) == null, "Seller cannot select a payment");
            check(market.choice(game, OWNER, 0) == null, "Decline is never a choice");

            SOCPlayer seller = game.getPlayer(chooseCounter ? 0 : 3);
            int needed = chooseCounter ? 2 : 1;
            seller.getResources().subtract(2, SOCResourceConstants.WOOD);
            check(market.choice(game, OWNER, winner) == null, "Server rechecks current seller cash");
            seller.getResources().add(2, SOCResourceConstants.WOOD);
            if (chooseCounter)
            {
                SOCTradeOffer exact = seller.getCurrentOffer();
                seller.setCurrentOffer(new SOCTradeOffer(GAME, seller.getPlayerNumber(),
                    exact.getTo(), WOOD, ORE));
                check(market.choice(game, OWNER, winner) == null, "Same seller cannot silently replace typed counter");
                seller.setCurrentOffer(exact);
            }

            TabletopTradeMarket.Payment payment = market.choice(game, OWNER, winner);
            check(payment != null, "A funded original or revision is selectable");
            check(payment.offering == (chooseCounter ? seller.getPlayerNumber() : OWNER),
                "Live payment uses actual offer issuer for wallet orientation");
            game.makeTrade(payment.offering, payment.accepting);
            market.close(game, "settled", winner);
            check(game.getPlayer(OWNER).getResources().getAmount(SOCResourceConstants.WOOD) == needed
                && game.getPlayer(OWNER).getResources().getAmount(SOCResourceConstants.ORE) == 0
                && seller.getResources().getAmount(SOCResourceConstants.ORE) == 1
                && seller.getResources().getAmount(SOCResourceConstants.WOOD) == 2 - needed,
                "Real referee cash ledger matches confirmed typed price");
            check(TabletopTradeMarket.snapshot(game) == null && TabletopTradeMarket.lastUpdate(game).getChoiceId() == winner,
                "Terminal receipt keeps paid identity and closes the live invitation");
            for (int seat = 0; seat < 4; ++seat)
                check(game.getPlayer(seat).getCurrentOffer() == null, "All competing prices are cleared");
        }
        finally
        {
            game.releaseMonitor();
        }
    }

    private static void unpaid()
    {
        SOCGame game = game(true);
        game.takeMonitor();
        try
        {
            TabletopTradeMarket stage = start(game);
            long first = stage.generation();
            check(!stage.reply(game, 0, SOCTabletopTrade.counter(GAME, first, ORE, WOOD)),
                "Unfunded seller price is rejected");
            check(!stage.reply(game, 0, SOCTabletopTrade.counter(GAME, first, WOOD, ORE)),
                "Identical original price must be recorded as willingness");
            stage.expireReplies(game);
            check(stage.update().getOutcome().equals("no_partner"), "No seller responses end unpaid");
            check(stage.update().getReplies().stream().allMatch(reply -> reply.getKind().equals("declined")),
                "All missing replies become public declines in canonical order");
            TabletopTradeMarket second = start(game);
            check(second.generation() != first, "Same-turn re-issue uses a fresh generation");
            check(TabletopTradeMarket.forRequest(game, SOCTabletopTrade.cancel(GAME, first)) == null,
                "Delayed cancel cannot close a fresh generation");
            check(second.reply(game, 0, SOCTabletopTrade.accept(GAME, second.generation())),
                "Valid buffered willingness");
            check(!second.cancel(game, 0), "Seller cannot withdraw owner's original");
            check(second.cancel(game, OWNER), "Owner can withdraw while asynchronous replies are pending");
            check(second.update().getOutcome().equals("cancelled")
                && second.update().getReplies().get(1).getKind().equals("willing"),
                "Withdrawal preserves effective public reply history without paying");
            noExchange(game);
        }
        finally
        {
            game.releaseMonitor();
        }
    }

    private static void inactivityClock()
    {
        final SOCGame game = game(true);
        final long untouched = 123L;
        final SOCResourceSet give = new SOCResourceSet(0, 0, 4, 0, 0, 0);
        final SOCResourceSet get = new SOCResourceSet(1, 0, 0, 0, 0, 0);
        game.takeMonitor();
        try
        {
            game.getPlayer(OWNER).getResources().add(give);
            game.makeBankTrade(give, get);
            game.lastActionTime = untouched;
            final TabletopTradeMarket market = start(game);
            check(market != null && game.lastActionTime > untouched, "An accepted invitation refreshes activity");
            final long generation = market.generation();
            game.lastActionTime = untouched;
            check(start(game) == null && game.lastActionTime == untouched, "A duplicate invitation is inactive");
            check(TabletopTradeMarket.forRequest(game, SOCTabletopTrade.cancel(GAME, generation + 1)) == null
                && game.lastActionTime == untouched, "A stale generation is inactive");
            final SOCTabletopTrade buffered = SOCTabletopTrade.accept(GAME, generation);
            check(market.reply(game, 0, buffered) && game.lastActionTime > untouched,
                "A valid buffered seller reply refreshes activity before publication or payment");
            game.lastActionTime = untouched;
            check(!market.reply(game, 0, buffered) && game.lastActionTime == untouched, "A duplicate reply is inactive");
            check(!market.cancel(game, 0) && game.lastActionTime == untouched, "A non-owner withdrawal is inactive");
            check(market.cancel(game, OWNER) && game.lastActionTime > untouched, "A valid withdrawal refreshes activity");
            check(game.canMakeBankTrade(get, give), "Unpaid activity does not clear the ordinary bank undo");

            final TabletopTradeMarket timeout = start(game);
            game.lastActionTime = untouched;
            timeout.expireReplies(game);
            check("no_partner".equals(timeout.update().getOutcome()) && game.lastActionTime == untouched,
                "A synthetic deadline decline is inactivity, not new player action");
            game.makeBankTrade(get, give);
            check(game.getPlayer(OWNER).getResources().getAmount(SOCResourceConstants.SHEEP) == 4,
                "The previously funded undo still returns its actual cards");
        }
        finally
        {
            game.releaseMonitor();
        }
    }

    public static void main(String[] args) throws Exception
    {
        System.setProperty(PROPERTY, "true");
        check(start(game(false)) == null, "Remote games stay stock even if local property is active");
        settled(false);
        settled(true);
        unpaid();
        inactivityClock();
        System.clearProperty(PROPERTY);
        check(start(game(true)) == null, "Ordinary local Practice does not enter deferred market");
        System.out.println("Tabletop trade tests passed.");
    }
}
