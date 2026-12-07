/**
 * Focused finite-bank fixtures for the opt-in four-seat Practice referee.
 * Run with java -ea soc.game.TabletopPracticeBankTest.
 */
package soc.game;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Random;

import soc.message.SOCGameElements;
import soc.message.SOCMessage;

public final class TabletopPracticeBankTest
{
    private static final String PROPERTY = "jsettlers.tabletopPractice";

    private static SOCGame seatGame(final boolean practice, final boolean server)
    {
        return seatGame(new SOCGame("test finite bank"), practice, server);
    }

    private static SOCGame seatGame(final SOCGame game, final boolean practice, final boolean server)
    {
        game.isPractice = practice;
        for (int seat = 0; seat < 4; ++seat)
            game.addPlayer("seat " + seat, seat);
        if (server)
            game.initAtServer();
        game.setCurrentPlayerNumber(0);
        game.setGameState(SOCGame.PLAY1);
        return game;
    }

    private static void check(final boolean passed, final String description)
    {
        if (! passed)
            throw new AssertionError(description);
    }

    private static SOCResourceSet of(final int amount, final int type)
    {
        final SOCResourceSet cards = new SOCResourceSet();
        cards.add(amount, type);
        return cards;
    }

    private static void assertRejects(final Runnable mutation, final String description)
    {
        try
        {
            mutation.run();
        }
        catch (IllegalArgumentException expected)
        {
            return;
        }
        throw new AssertionError(description);
    }

    private static void production()
    {
        final SOCResourceSet p0 = new SOCResourceSet(2, 1, 1, 0, 0, 0);
        final SOCResourceSet p2 = new SOCResourceSet(0, 2, 1, 0, 1, 0);
        final SOCResourceSet p3 = new SOCResourceSet(0, 0, 0, 0, 1, 0);
        SOCGame.limitTabletopProduction(new SOCResourceSet[]{p0, null, p2, p3}, new int[]{1, 2, 2, 0, 0});
        check(p0.equals(new SOCResourceSet(1, 0, 1, 0, 0, 0)), "sole claimant must take the last brick");
        check(p2.equals(new SOCResourceSet(0, 0, 1, 0, 0, 0)), "nobody gets shared shortage");
        check(p3.getTotal() == 0, "zero stock must never pay a claim");
    }

    private static void authoritativeRoll() throws Exception
    {
        final SOCGame game = seatGame(new SOCGame("integrated production fixture")
        {
            @Override
            public SOCResourceSet getResourcesGainedFromRoll(final SOCPlayer player, final int roll)
            {
                final int seat = player.getPlayerNumber();
                if (seat == 0)
                    return new SOCResourceSet(2, 1, 1, 0, 0, 0);
                if (seat == 1)
                    return new SOCResourceSet(0, 2, 1, 0, 0, 0);
                return new SOCResourceSet();
            }
        }, true, true);
        final SOCResourceSet held = game.getPlayer(2).getResources();
        held.add(18, SOCResourceConstants.CLAY);
        held.add(17, SOCResourceConstants.ORE);
        final Field roller = SOCGame.class.getDeclaredField("rand");
        roller.setAccessible(true);
        roller.set(game, new Random()
        {
            @Override
            public int nextInt()
            {
                return 1;
            }
        });
        game.setGameState(SOCGame.ROLL_OR_CARD);
        game.rollDice();
        check(game.getCurrentDice() == 4, "deterministic non-seven roll");
        check(game.getPlayer(0).getRolledResources().equals(new SOCResourceSet(1, 0, 1, 0, 0, 0)),
            "actual server production message uses finite grants");
        check(game.getPlayer(1).getRolledResources().equals(new SOCResourceSet(0, 0, 1, 0, 0, 0)),
            "server reducer did not pay shared ore to either claimant");
        check(game.getTabletopBankAmount(SOCResourceConstants.CLAY) == 0, "server moves last clay");
        check(game.getTabletopBankAmount(SOCResourceConstants.ORE) == 2, "server leaves shared shortage untouched");
    }

    private static void maritimeAndReturns()
    {
        final SOCGame game = seatGame(true, true);
        final SOCResourceSet owner = game.getPlayer(0).getResources();
        final SOCResourceSet peer = game.getPlayer(1).getResources();
        owner.add(8, SOCResourceConstants.WOOD);
        owner.add(1, SOCResourceConstants.CLAY);
        peer.add(19, SOCResourceConstants.ORE);
        final SOCResourceSet give = of(4, SOCResourceConstants.WOOD);
        final SOCResourceSet demand = of(1, SOCResourceConstants.ORE);
        check(! game.canMakeBankTrade(give, demand), "depleted ore maritime trade rejected");
        assertRejects(() -> game.makeBankTrade(give, demand), "direct mutation must not overdraw stock");

        peer.subtract(1, SOCResourceConstants.ORE);
        check(game.canMakeBankTrade(give, demand), "last ore is payable");
        game.makeBankTrade(give, demand);
        check(game.getTabletopBankAmount(SOCResourceConstants.ORE) == 0, "paid last ore");
        check(game.getTabletopBankAmount(SOCResourceConstants.WOOD) == 15, "maritime deposit replenishes wood");

        check(game.canMakeBankTrade(demand, give), "undo returns the same four wood");
        game.makeBankTrade(demand, give);
        check((owner.getAmount(SOCResourceConstants.WOOD) == 8)
            && (game.getTabletopBankAmount(SOCResourceConstants.ORE) == 1), "undo restored both sides");
        check(! game.canMakeBankTrade(demand, give), "undo cannot be repeated");

        game.buyRoad(0);
        check(game.getTabletopBankAmount(SOCResourceConstants.CLAY) == 19, "purchase replenished clay");
        check(game.cancelBuildRoad(0), "cancel returns road reservation");
        check(game.getTabletopBankAmount(SOCResourceConstants.CLAY) == 18, "refund removes clay again");

        game.setGameState(SOCGame.WAITING_FOR_DISCARDS);
        game.getPlayer(0).setNeedToDiscard(true);
        game.discard(0, of(4, SOCResourceConstants.WOOD));
        check(game.getTabletopBankAmount(SOCResourceConstants.WOOD) == 15, "discard replenished the bank");

        game.removePlayer("seat 1", true);
        check(game.getTabletopBankAmount(SOCResourceConstants.ORE) == 1, "replacement cannot mint a bank refund");
    }

    private static void plenty()
    {
        final SOCGame game = seatGame(true, true);
        final SOCPlayer owner = game.getPlayer(0);
        owner.getInventory().addItem(new SOCDevCard(SOCDevCardConstants.DISC, false));
        final SOCResourceSet peer = game.getPlayer(1).getResources();
        for (int type = SOCResourceConstants.CLAY; type <= SOCResourceConstants.WOOD; ++type)
            peer.add(19, type);
        check(! game.canPlayDiscovery(0), "Discovery blocked when bank is empty");
        peer.subtract(1, SOCResourceConstants.WOOD);
        peer.subtract(1, SOCResourceConstants.CLAY);
        check(game.canPlayDiscovery(0) && game.getTabletopDiscoveryPickCount() == 2, "two available types");
        check(! game.isTabletopDiscoveryPick(of(2, SOCResourceConstants.WOOD)), "two wood exceeds stock");
        check(! game.isTabletopDiscoveryPick(of(1, SOCResourceConstants.WOOD)), "singleton while two resources remain");

        peer.add(1, SOCResourceConstants.CLAY);
        game.playDiscovery();
        check(game.getTabletopDiscoveryPickCount() == 1, "one stock allows singleton");
        check(! game.canDoDiscoveryAction(of(1, SOCResourceConstants.ORE)), "requested kind unavailable");
        assertRejects(() -> game.doDiscoveryAction(of(1, SOCResourceConstants.ORE)), "direct invalid pick refused");
        final SOCResourceSet pick = of(1, SOCResourceConstants.WOOD);
        check(game.canDoDiscoveryAction(pick), "last wood is available");
        game.doDiscoveryAction(pick);
        check(game.getTabletopBankAmount(SOCResourceConstants.WOOD) == 0, "resolved singleton from real stock");
        check(game.getGameState() == SOCGame.PLAY1, "Plenty restores the earlier phase");
    }

    private static void publicProtocol()
    {
        final SOCGame view = seatGame(true, false);
        view.getPlayer(1).getResources().add(40, SOCResourceConstants.UNKNOWN);
        check(view.getTabletopBankSnapshot() == null && view.getTabletopBankAmount(SOCResourceConstants.WOOD) == -1,
            "a client with partial hands must not synthesize bank stock");
        final int[] source = new int[]{10, 0, 3, 1, 6};
        final SOCGameElements bank = SOCGameElements.tabletopBank(view.getName(), source);
        final SOCGameElements parsed = (SOCGameElements) SOCMessage.toMsg(bank.toCmd());
        check((parsed != null) && Arrays.equals(source, parsed.getTabletopBankSnapshot()), "wire round trip");
        final int[] incoming = parsed.getTabletopBankSnapshot();
        view.setTabletopBankSnapshot(incoming);
        incoming[1] = 9;
        check(view.getTabletopBankAmount(SOCResourceConstants.ORE) == 0, "published aggregate not caller-mutable");
        check(view.getPlayer(1).getResources().getAmount(SOCResourceConstants.UNKNOWN) == 40, "no hidden hand changes");
        final SOCGameElements incomplete = new SOCGameElements(view.getName(), SOCGameElements.GEType.TABLETOP_BANK_ORE, 7);
        check(incomplete.getTabletopBankSnapshot() == null, "partial wire snapshots are ignored");
        assertRejects(() -> view.setTabletopBankSnapshot(new int[]{19, 7, 4, 3, -1}), "invalid snapshot rejected");
        check(view.getTabletopBankAmount(SOCResourceConstants.ORE) == 0, "failed snapshot cannot replace prior stock");
        check(seatGame(false, true).getTabletopBankSnapshot() == null, "ordinary online game unaffected");
        System.clearProperty(PROPERTY);
        check(seatGame(true, true).getTabletopBankSnapshot() == null, "ordinary local game unchanged");
    }

    public static void main(final String[] args) throws Exception
    {
        System.setProperty(PROPERTY, "true");
        production();
        authoritativeRoll();
        maritimeAndReturns();
        plenty();
        publicProtocol();
        System.out.println("Five tabletop Practice bank fixtures passed");
    }
}
