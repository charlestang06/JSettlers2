// SPDX-License-Identifier: GPL-3.0-or-later
package soc.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import soc.game.SOCGame;
import soc.game.SOCPlayer;
import soc.game.SOCResourceConstants;
import soc.game.SOCResourceSet;
import soc.game.SOCTradeOffer;
import soc.message.SOCTabletopTrade;

/** One deferred-settlement invitation, with asynchronous ingress and clockwise public replies. */
public final class TabletopTradeMarket
{
    private static final Map<SOCGame, TabletopTradeMarket> MARKETS =
        Collections.synchronizedMap(new WeakHashMap<>());
    private static final AtomicLong IDS = new AtomicLong();

    private final long generation = IDS.incrementAndGet();
    private final int owner, turn, audienceMask;
    private final SOCTradeOffer original;
    private final String ownerName;
    private final List<Integer> seats = new ArrayList<>();
    private final String[] names;
    private final SOCTabletopTrade.Reply[] buffered;
    private final SOCTradeOffer[] revisions;
    private int published;
    private volatile SOCTabletopTrade last;

    private TabletopTradeMarket(SOCGame game, SOCPlayer player, SOCTradeOffer offer)
    {
        owner = player.getPlayerNumber();
        turn = game.getTurnCount();
        ownerName = player.getName();
        original = offer;
        names = new String[game.maxPlayers];
        buffered = new SOCTabletopTrade.Reply[game.maxPlayers];
        revisions = new SOCTradeOffer[game.maxPlayers];
        int mask = 0;
        for (int offset = 1; offset < game.maxPlayers; ++offset)
        {
            int seat = (owner + offset) % game.maxPlayers;
            if (offer.getTo()[seat])
            {
                seats.add(seat);
                names[seat] = game.getPlayer(seat).getName();
                mask |= 1 << seat;
            }
        }
        audienceMask = mask;
        last = state("open", 0);
    }

    /** Immutable public update, including the latest terminal state of this game. */
    public static SOCTabletopTrade lastUpdate(SOCGame game)
    {
        TabletopTradeMarket market = MARKETS.get(game);
        return market == null ? null : market.last;
    }

    /** The current open invitation, or null. Call with the game monitor for a consistent game view. */
    public static SOCTabletopTrade snapshot(SOCGame game)
    {
        TabletopTradeMarket market = active(game);
        return market == null ? null : market.last;
    }

    static TabletopTradeMarket active(SOCGame game)
    {
        TabletopTradeMarket market = MARKETS.get(game);
        return market != null && market.isCurrent(game) ? market : null;
    }

    static TabletopTradeMarket forRequest(SOCGame game, SOCTabletopTrade request)
    {
        TabletopTradeMarket market = active(game);
        return market != null && !request.isState() && game.getName().equals(request.getGame())
            && market.generation == request.getGeneration() ? market : null;
    }

    private boolean isCurrent(SOCGame game)
    {
        return "open".equals(last.getOutcome()) && game.getGameState() == SOCGame.PLAY1
            && game.getCurrentPlayerNumber() == owner && game.getTurnCount() == turn
            && ownerName.equals(game.getPlayer(owner).getName()) && !game.isSeatVacant(owner)
            && game.getPlayer(owner).getCurrentOffer() == original;
    }

    /** Start only under the game monitor using the authoritative connection's player. */
    static TabletopTradeMarket start(SOCGame game, SOCPlayer player, SOCTradeOffer proposal)
    {
        int owner = player.getPlayerNumber();
        boolean[] recipients = proposal.getTo();
        if (!game.isTabletopPractice() || !game.getName().equals(proposal.getGame()) || proposal.getFrom() != owner
            || game.getGameState() != SOCGame.PLAY1 || game.getCurrentPlayerNumber() != owner
            || game.isGameOptionSet("NT") || active(game) != null || recipients.length != game.maxPlayers
            || recipients[owner] || !validPrice(proposal.getGiveSet(), proposal.getGetSet())
            || !player.getResources().contains(proposal.getGiveSet()))
            return null;
        boolean any = false;
        for (int i = 0; i < recipients.length; ++i)
            if (recipients[i])
            {
                if (game.isSeatVacant(i))
                    return null;
                any = true;
            }
        if (!any)
            return null;
        clearStanding(game);
        final SOCTradeOffer root = new SOCTradeOffer(game.getName(), owner, recipients.clone(),
            proposal.getGiveSet().copy(), proposal.getGetSet().copy());
        player.setCurrentOffer(root);
        TabletopTradeMarket market = new TabletopTradeMarket(game, player, root);
        MARKETS.put(game, market);
        // An accepted negotiation is activity even before any cards move. Only update the clock;
        // the prior bank trade remains undoable until a physical action supersedes it.
        game.lastActionTime = System.currentTimeMillis();
        return market;
    }

    private static boolean validPrice(SOCResourceSet give, SOCResourceSet get)
    {
        if (give == null || get == null || give.getAmount(SOCResourceConstants.UNKNOWN) != 0
            || get.getAmount(SOCResourceConstants.UNKNOWN) != 0)
            return false;
        int offered = 0, asked = 0;
        for (int resource = SOCResourceConstants.CLAY; resource <= SOCResourceConstants.WOOD; ++resource)
        {
            int a = give.getAmount(resource), b = get.getAmount(resource);
            if (a < 0 || b < 0 || a > 1000 || b > 1000 || (a != 0 && b != 0))
                return false;
            offered += a;
            asked += b;
        }
        return offered > 0 && asked > 0;
    }

    private SOCTabletopTrade.Reply absence(int seat, String status)
    {
        return new SOCTabletopTrade.Reply(seat, status, 0, SOCResourceSet.EMPTY_SET, SOCResourceSet.EMPTY_SET);
    }

    private SOCTabletopTrade state(String outcome, long chosen)
    {
        List<SOCTabletopTrade.Reply> publicReplies = new ArrayList<>();
        for (int i = 0; i < seats.size(); ++i)
        {
            int seat = seats.get(i);
            publicReplies.add(i < published ? buffered[seat] : absence(seat, "pending"));
        }
        int next = "open".equals(outcome) ? (published == seats.size() ? owner : seats.get(published)) : -1;
        return SOCTabletopTrade.state(original.getGame(), generation, owner, audienceMask, next, outcome, chosen,
            original.getGiveSet(), original.getGetSet(), publicReplies);
    }

    long generation() { return generation; }
    SOCTabletopTrade update() { return last; }

    private boolean matchesSeat(SOCGame game, int seat)
    {
        return seat >= 0 && seat < game.maxPlayers && !game.isSeatVacant(seat)
            && names[seat] != null && names[seat].equals(game.getPlayer(seat).getName());
    }

    private void drain(SOCGame game)
    {
        final int before = published;
        while (published < seats.size() && buffered[seats.get(published)] != null)
        {
            final int seat = seats.get(published++);
            if (revisions[seat] != null)
                game.getPlayer(seat).setCurrentOffer(revisions[seat]);
        }
        if (published == seats.size() && !hasChoice())
            close(game, "no_partner", 0);
        else if (published != before)
            last = state("open", 0);
    }

    private boolean hasChoice()
    {
        for (int seat : seats)
            if (buffered[seat] != null && buffered[seat].getId() > 0)
                return true;
        return false;
    }

    /** Accept each addressed seller's first reply and publish only the contiguous clockwise prefix. */
    boolean reply(SOCGame game, int seat, SOCTabletopTrade request)
    {
        if (!matchesSeat(game, seat) || buffered[seat] != null)
            return false;
        SOCPlayer seller = game.getPlayer(seat);
        SOCTabletopTrade.Reply reply;
        switch (request.getAction())
        {
        case SOCTabletopTrade.ACCEPT:
            if (!seller.getResources().contains(original.getGetSet()))
                return false;
            reply = new SOCTabletopTrade.Reply(seat, "willing", IDS.incrementAndGet(),
                original.getGiveSet(), original.getGetSet());
            break;
        case SOCTabletopTrade.DECLINE:
            reply = absence(seat, "declined");
            break;
        case SOCTabletopTrade.COUNTER:
            SOCResourceSet give = request.getGive(), get = request.getGet();
            if (!validPrice(give, get) || !seller.getResources().contains(give)
                || (give.equals(original.getGetSet()) && get.equals(original.getGiveSet())))
                return false;
            boolean[] to = new boolean[game.maxPlayers];
            to[owner] = true;
            revisions[seat] = new SOCTradeOffer(game.getName(), seat, to, give, get);
            reply = new SOCTabletopTrade.Reply(seat, "counter", IDS.incrementAndGet(), get, give);
            break;
        default:
            return false;
        }
        buffered[seat] = reply;
        drain(game);
        game.lastActionTime = System.currentTimeMillis();
        return true;
    }

    void expireReplies(SOCGame game)
    {
        for (int seat : seats)
            if (buffered[seat] == null)
                buffered[seat] = absence(seat, "declined");
        drain(game);
    }

    boolean cancel(SOCGame game, int actor)
    {
        if (actor != owner)
            return false;
        expireReplies(game);
        if ("open".equals(last.getOutcome()))
            close(game, "cancelled", 0);
        game.lastActionTime = System.currentTimeMillis();
        return true;
    }

    Payment choice(SOCGame game, int actor, long id)
    {
        if (actor != owner || id <= 0 || !isCurrent(game) || published != seats.size())
            return null;
        for (int seat : seats)
        {
            if (buffered[seat].getId() != id || !matchesSeat(game, seat))
                continue;
            boolean revised = revisions[seat] != null;
            int offering = revised ? seat : owner, accepting = revised ? owner : seat;
            SOCTradeOffer price = revised ? revisions[seat] : original;
            if (game.getPlayer(offering).getCurrentOffer() == price
                && price.getTo()[accepting] && game.canMakeTrade(offering, accepting))
                return new Payment(offering, accepting);
        }
        return null;
    }

    void close(SOCGame game, String reason, long selected)
    {
        last = state(reason, selected);
        clearStanding(game);
    }

    private static void clearStanding(SOCGame game)
    {
        for (int i = 0; i < game.maxPlayers; ++i)
            game.getPlayer(i).setCurrentOffer(null);
    }

    static final class Payment
    {
        final int offering, accepting;

        Payment(int offering, int accepting)
        {
            this.offering = offering;
            this.accepting = accepting;
        }
    }
}
