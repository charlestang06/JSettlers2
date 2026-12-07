// SPDX-License-Identifier: GPL-3.0-only
package soc.web;

import java.util.Arrays;
import java.util.List;
import soc.game.SOCGame;
import soc.game.SOCResourceConstants;
import soc.game.SOCResourceSet;
import soc.message.SOCMessage;
import soc.message.SOCTabletopTrade;

/** Read actual public wire and create exact actions, without a model or a browser. */
public final class TabletopWireTest {
    private static final long GENERATION = 9007199254740999L;
    private static final int ORE = SOCResourceConstants.ORE, WOOD = SOCResourceConstants.WOOD;
    private static final int WHEAT = SOCResourceConstants.WHEAT;

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static SOCResourceSet cards(int type, int amount) {
        SOCResourceSet set = new SOCResourceSet();
        set.add(amount, type);
        return set;
    }

    private static SOCTabletopTrade decode(String wire) {
        return (SOCTabletopTrade) SOCMessage.toMsg(wire);
    }

    public static void main(String[] args) {
        System.setProperty("jsettlers.tabletopPractice", "true");
        SOCGame game = new SOCGame("test room");
        check(!TabletopWire.enabled(game), "online or non-Practice games must retain stock rules");
        game.isPractice = true;
        check(TabletopWire.enabled(game), "local classic Practice should enable the fork");
        int[] order = {WOOD, SOCResourceConstants.CLAY, SOCResourceConstants.SHEEP, WHEAT, ORE};
        check(TabletopWire.bank(game, order) == null && TabletopWire.plentyCount(game) == 0,
            "never infer an unpublished public bank from player data");
        game.setTabletopBankSnapshot(new int[] {2, 1, 0, 3, 4});
        check(Arrays.equals(TabletopWire.bank(game, order), new int[] {4, 2, 0, 3, 1})
            && TabletopWire.plentyCount(game) == 2 && !TabletopWire.canPick(game, cards(ORE, 2)),
            "bank must be authoritative, reordered for the UI and deducted from Plenty eligibility");
        game.setTabletopBankSnapshot(new int[] {0, 1, 0, 0, 0});
        check(TabletopWire.plentyCount(game) == 1 && TabletopWire.canPick(game, cards(ORE, 1))
            && !TabletopWire.canPick(game, cards(WOOD, 1)), "the sole stocked card is the only legal Plenty pick");

        SOCResourceSet ore = cards(ORE, 1), wood = cards(WOOD, 1), wheat = cards(WHEAT, 2);
        SOCTabletopTrade.Reply willingness = new SOCTabletopTrade.Reply(0, "willing", GENERATION + 1, ore, wood);
        SOCTabletopTrade.Reply counter = new SOCTabletopTrade.Reply(1, "counter", GENERATION + 2, ore, wheat);
        SOCTabletopTrade opened = SOCTabletopTrade.state(game.getName(), GENERATION, 3, 3, 3, "open",
            0L, ore, wood, List.of(willingness, counter));
        SOCMessage view = SOCMessage.toMsg(opened.toCmd());
        TabletopWire.Market market = TabletopWire.market(view);
        check(TabletopWire.isMarket(view) && market.open() && market.ready() && market.owner == 3
            && market.id == GENERATION && market.reply(0).payable() && market.reply(2) == null
            && market.reply(1).get.equals(wheat) && market.reply(1).id == GENERATION + 2,
            "public typed market or exact 64-bit reply identity changed transport");
        SOCTabletopTrade choose = decode(TabletopWire.confirm(game.getName(), market, market.reply(1).id));
        check(choose.getGeneration() == GENERATION && choose.getChoiceId() == GENERATION + 2
            && "choose".equals(choose.getAction()), "confirmation does not bind both IDs");
        SOCTabletopTrade revision = decode(TabletopWire.counter(game.getName(), market, wheat, ore));
        check(revision.getGive().equals(wheat) && revision.getGet().equals(ore) && "counter".equals(revision.getAction()),
            "counter request must retain seller's give/get direction");
        check("accept".equals(decode(TabletopWire.respond(game.getName(), market, true)).getAction())
            && "decline".equals(decode(TabletopWire.respond(game.getName(), market, false)).getAction())
            && "cancel".equals(decode(TabletopWire.withdraw(game.getName(), market)).getAction()),
            "browser reply and withdrawal must use the fork wire");
        SOCTabletopTrade settled = SOCTabletopTrade.state(game.getName(), GENERATION, 3, 3, -1, "settled",
            GENERATION + 2, ore, wood, List.of(willingness, counter));
        TabletopWire.Market closure = TabletopWire.market(decode(settled.toCmd()));
        check(!closure.open() && !closure.ready() && closure.choice == GENERATION + 2
            && "settled".equals(closure.outcome), "a real terminal selection must remain identifiable");
        System.out.println("Tabletop Web public bank and typed generation/receipt wire passed");
    }
}
