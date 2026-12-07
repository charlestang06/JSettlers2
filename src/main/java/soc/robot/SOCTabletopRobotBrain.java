// SPDX-License-Identifier: GPL-3.0-only
package soc.robot;

import java.util.Arrays;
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

/** The stock negotiator and board play with the local tabletop market's two-stage settlement. */
final class SOCTabletopRobotBrain extends SOCRobotBrain
{
    private SOCTradeOffer pending;
    private SOCTabletopTrade market;
    private long acknowledged, closedThrough, sentReply, sentChoice;
    private int marketTurn = -1;

    SOCTabletopRobotBrain(SOCRobotClient client, SOCRobotParameters params, SOCGame game, CappedQueue<SOCMessage> inbox)
    {
        super(client, params, game, inbox);
    }

    /** Wake through an existing stock event hook, without moving the public view ahead of earlier cash updates. */
    static final class MarketWake extends SOCMakeOffer
    {
        final SOCTabletopTrade snapshot;

        MarketWake(SOCTabletopTrade snapshot)
        {
            super(snapshot.getGame(), original(snapshot));
            this.snapshot = snapshot;
        }

        private static SOCTradeOffer original(SOCTabletopTrade snapshot)
        {
            final boolean[] audience = new boolean[4];
            for (final SOCTabletopTrade.Reply reply : snapshot.getReplies())
                audience[reply.getSeat()] = true;
            return new SOCTradeOffer(snapshot.getGame(), snapshot.getOwner(), audience,
                snapshot.getGive(), snapshot.getGet());
        }
    }

    @Override
    protected boolean makeOffer(SOCBuildPlan plan)
    {
        if (! super.makeOffer(plan))
            return false;
        pending = new SOCTradeOffer(ourPlayerData.getCurrentOffer());
        return true;
    }

    @Override
    protected void handleMAKEOFFER(SOCMakeOffer event)
    {
        if (! (event instanceof MarketWake))
            return;  // The stock echo has no invitation generation.
        final SOCTabletopTrade snapshot = ((MarketWake) event).snapshot;
        final long id = snapshot.getGeneration();
        if ((id <= closedThrough) || ((market != null) && (id < market.getGeneration())))
            return;
        if (! "open".equals(snapshot.getOutcome()))
        {
            market = null;
            closedThrough = id;
            if (id == acknowledged)
            {
                if (! "settled".equals(snapshot.getOutcome()))
                    negotiator.addToOffersMade(pending);
                releaseTrade();
            }
            else if ("settled".equals(snapshot.getOutcome()))
            {
                for (final SOCTabletopTrade.Reply reply : snapshot.getReplies())
                    if ((reply.getId() == snapshot.getChoiceId()) && (reply.getSeat() == ourPlayerNumber))
                    {
                        resetBuildingPlan();
                        negotiator.setTargetPiece(ourPlayerNumber, (SOCBuildPlan) null);
                        break;
                    }
            }
            return;
        }

        final boolean first = (market == null) || (id != market.getGeneration());
        market = snapshot;
        marketTurn = game.getTurnCount();
        final int owner = snapshot.getOwner();
        final SOCTradeOffer original = event.getOffer();

        if (owner == ourPlayerNumber)
        {
            if ((pending != null) && (acknowledged == 0) && Arrays.equals(original.getTo(), pending.getTo())
                && original.getGiveSet().equals(pending.getGiveSet()) && original.getGetSet().equals(pending.getGetSet()))
                acknowledged = id;
            if (snapshot.getNextSeat() != owner)
                return;
            if (sentChoice == id)
            {
                // The referee sends a repeated ready frame to this owner only after rejecting its exact choice.
                client.put(SOCTabletopTrade.cancel(game.getName(), id).toCmd());
                return;
            }
            sentChoice = id;
            choosePrice(snapshot);
        }
        else
        {
            game.getPlayer(owner).setCurrentOffer(original);
            if (first)
                negotiator.recordResourcesFromOffer(original);
            if ((snapshot.getNextSeat() == ourPlayerNumber) && (sentReply != id))
            {
                sentReply = id;
                replyTo(snapshot, original);
            }
        }
    }

    private void replyTo(SOCTabletopTrade snapshot, SOCTradeOffer original)
    {
        final long id = snapshot.getGeneration();
        final int answer = considerOffer(original);
        final SOCResourceSet wallet = ourPlayerData.getResources();
        if ((answer == SOCRobotNegotiator.ACCEPT_OFFER) && wallet.contains(original.getGetSet()))
        {
            client.put(SOCTabletopTrade.accept(game.getName(), id).toCmd());
            return;
        }
        if (answer == SOCRobotNegotiator.COUNTER_OFFER)
        {
            final SOCTradeOffer counter = negotiator.makeCounterOffer(original);
            if ((counter != null) && wallet.contains(counter.getGiveSet())
                && (counter.getGiveSet().getTotal() > 0) && (counter.getGetSet().getTotal() > 0)
                && ! counter.getGiveSet().contains(SOCResourceConstants.UNKNOWN)
                && ! counter.getGetSet().contains(SOCResourceConstants.UNKNOWN)
                && ! (counter.getGiveSet().equals(original.getGetSet())
                    && counter.getGetSet().equals(original.getGiveSet())))
            {
                client.put(SOCTabletopTrade.counter(game.getName(), id, counter.getGiveSet(), counter.getGetSet()).toCmd());
                return;
            }
        }
        client.put(SOCTabletopTrade.decline(game.getName(), id).toCmd());
    }

    private void choosePrice(SOCTabletopTrade snapshot)
    {
        final long id = snapshot.getGeneration();
        for (final SOCTabletopTrade.Reply reply : snapshot.getReplies())
        {
            if (! ourPlayerData.getResources().contains(reply.getGive()))
                continue;
            if ("willing".equals(reply.getKind()))
            {
                client.put(SOCTabletopTrade.choose(game.getName(), id, reply.getId()).toCmd());
                return;
            }
            if ("counter".equals(reply.getKind()))
            {
                final boolean[] to = new boolean[game.maxPlayers];
                to[ourPlayerNumber] = true;
                final SOCTradeOffer sellerPrice = new SOCTradeOffer(game.getName(), reply.getSeat(), to,
                    reply.getGet(), reply.getGive());
                if (negotiator.considerOffer2(sellerPrice, ourPlayerNumber) == SOCRobotNegotiator.ACCEPT_OFFER)
                {
                    client.put(SOCTabletopTrade.choose(game.getName(), id, reply.getId()).toCmd());
                    return;
                }
            }
        }
        client.put(SOCTabletopTrade.cancel(game.getName(), id).toCmd());
    }

    @Override
    protected void planAndDoActionForPLAY1()
    {
        if ((pending == null) && ((market == null) || (market.getOwner() != ourPlayerNumber)))
            super.planAndDoActionForPLAY1();
    }

    @Override
    protected void handleTradeResponse(int player, boolean accepted)
    {
        // Normal cash messages still update the local hands; only the typed close releases the wait.
    }

    @Override
    protected void handleREJECTOFFER(SOCRejectOffer message)
    {
        if ((message.getReasonCode() == SOCRejectOffer.REASON_CANNOT_MAKE_OFFER)
            && (message.getPlayerNumber() == ourPlayerNumber))
        {
            if ((pending != null) && (acknowledged == 0))
            {
                negotiator.addToOffersMade(pending);
                super.handleREJECTOFFER(message);
                releaseTrade();
            }
        }
        else
        {
            super.handleREJECTOFFER(message);
        }
    }

    @Override
    protected void tradeStopWaitingClearOffer()
    {
        // The referee broadcasts expiry or exact rejected submission, including for an unacknowledged offer.
    }

    @Override
    protected boolean tradeWithBank(SOCBuildPlan plan)
    {
        if ((plan == null) || plan.isEmpty() || ourPlayerData.getResources().contains(plan.getFirstPieceResources()))
            return false;
        final SOCTradeOffer price = negotiator.getOfferToBank(plan, ourPlayerData.getResources());
        if ((price == null) || (game.getTabletopBankSnapshot() == null)
            || ! game.canMakeBankTrade(price.getGiveSet(), price.getGetSet()))
            return false;
        client.bankTrade(game, price.getGiveSet(), price.getGetSet());
        pause(2000);
        return true;
    }

    @Override
    protected void resetFieldsAndBuildingPlan()
    {
        if (marketTurn != game.getTurnCount())
        {
            if (market != null)
            {
                closedThrough = market.getGeneration();
                market = null;
            }
            if (pending != null)
                releaseTrade();
            marketTurn = game.getTurnCount();
        }
        super.resetFieldsAndBuildingPlan();
    }

    private void releaseTrade()
    {
        pending = null;
        acknowledged = 0;
        waitingForTradeResponse = false;
        counter = 0;
        ourPlayerData.setCurrentOffer(null);
    }
}
