// SPDX-License-Identifier: GPL-3.0-or-later
package soc.message;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import soc.game.SOCResourceConstants;
import soc.game.SOCResourceSet;

/** Public snapshots and generation-bound commands for opt-in local Practice. */
public final class SOCTabletopTrade extends SOCMessage implements SOCMessageForGame
{
    private static final long serialVersionUID = 1L;

    public static final String STATE = "state";
    public static final String ACCEPT = "accept";
    public static final String DECLINE = "decline";
    public static final String COUNTER = "counter";
    public static final String CHOOSE = "choose";
    public static final String CANCEL = "cancel";
    public static final String EXPIRE = "expire";

    private final String game, action, outcome;
    private final long generation, choiceId;
    private final int owner, audienceMask, nextSeat;
    private final SOCResourceSet give, get;
    private final List<Reply> replies;

    private SOCTabletopTrade(String game, String action, long generation, long choiceId,
        int owner, int audienceMask, int nextSeat, String outcome,
        SOCResourceSet give, SOCResourceSet get, List<Reply> replies)
    {
        if (!isSingleLineAndSafe(game) || generation <= 0)
            throw new IllegalArgumentException("Invalid tabletop trade identity");
        messageType = TABLETOPTRADE;
        this.game = game;
        this.action = action;
        this.generation = generation;
        this.choiceId = choiceId;
        this.owner = owner;
        this.audienceMask = audienceMask;
        this.nextSeat = nextSeat;
        this.outcome = outcome;
        this.give = give == null ? null : give.copy();
        this.get = get == null ? null : get.copy();
        this.replies = Collections.unmodifiableList(new ArrayList<>(replies));
    }

    public static SOCTabletopTrade state(String game, long generation, int owner, int audienceMask, int nextSeat,
        String outcome, long choiceId, SOCResourceSet give, SOCResourceSet get, List<Reply> replies)
    {
        final boolean open = "open".equals(outcome), settled = "settled".equals(outcome);
        if (owner < 0 || owner > 3 || (!open && !settled && !"cancelled".equals(outcome)
            && !"no_partner".equals(outcome) && !"expired".equals(outcome)) || (settled ? choiceId <= 0 : choiceId != 0))
            throw new IllegalArgumentException("Invalid tabletop snapshot header");
        int audience = 0, lastOffset = 0, pending = -1;
        boolean chosen = false;
        for (Reply reply : replies)
        {
            int offset = (reply.seat - owner + 4) % 4;
            boolean waiting = "pending".equals(reply.kind), declined = "declined".equals(reply.kind);
            if (reply.seat < 0 || reply.seat > 3 || offset <= lastOffset || (pending >= 0 && !waiting)
                || (!waiting && !declined && !"willing".equals(reply.kind) && !"counter".equals(reply.kind))
                || ((waiting || declined) ? reply.id != 0 : reply.id <= 0))
                throw new IllegalArgumentException("Invalid tabletop reply snapshot");
            audience |= 1 << reply.seat;
            lastOffset = offset;
            if (waiting && pending < 0)
                pending = reply.seat;
            if (settled && reply.id == choiceId)
                chosen = true;
        }
        if (audience == 0 || audience != audienceMask || (settled && !chosen) || (!open && pending >= 0)
            || nextSeat != (open ? (pending < 0 ? owner : pending) : -1))
            throw new IllegalArgumentException("Invalid tabletop snapshot order or choice");
        return new SOCTabletopTrade(game, STATE, generation, choiceId, owner, audienceMask, nextSeat, outcome,
            give, get, replies);
    }

    private static SOCTabletopTrade command(String game, String action, long generation, long choiceId,
        SOCResourceSet give, SOCResourceSet get)
    {
        return new SOCTabletopTrade(game, action, generation, choiceId, -1, 0, -1, "", give, get,
            Collections.emptyList());
    }

    public static SOCTabletopTrade accept(String game, long generation)
    {
        return command(game, ACCEPT, generation, 0, null, null);
    }

    public static SOCTabletopTrade decline(String game, long generation)
    {
        return command(game, DECLINE, generation, 0, null, null);
    }

    /** An incoming counter command uses the seller's direction. A state snapshot always uses the owner's. */
    public static SOCTabletopTrade counter(String game, long generation, SOCResourceSet sellerGives, SOCResourceSet sellerGets)
    {
        return command(game, COUNTER, generation, 0, sellerGives, sellerGets);
    }

    public static SOCTabletopTrade choose(String game, long generation, long replyId)
    {
        if (replyId <= 0)
            throw new IllegalArgumentException("Invalid tabletop reply");
        return command(game, CHOOSE, generation, replyId, null, null);
    }

    public static SOCTabletopTrade cancel(String game, long generation)
    {
        return command(game, CANCEL, generation, 0, null, null);
    }

    /** Internal only. The server accepts this message only without a client connection. */
    public static SOCTabletopTrade expire(String game, long generation)
    {
        return command(game, EXPIRE, generation, 0, null, null);
    }

    @Override
    public String getGame() { return game; }
    public String getAction() { return action; }
    public boolean isState() { return STATE.equals(action); }
    public long getGeneration() { return generation; }
    public long getChoiceId() { return choiceId; }
    public int getOwner() { return owner; }
    public int getAudienceMask() { return audienceMask; }
    public int getNextSeat() { return nextSeat; }
    public String getOutcome() { return outcome; }
    public SOCResourceSet getGive() { return give == null ? null : give.copy(); }
    public SOCResourceSet getGet() { return get == null ? null : get.copy(); }
    public List<Reply> getReplies() { return replies; }

    /** Snapshot terms are owner give/get. Pending and declined entries carry empty baskets. */
    public static final class Reply implements java.io.Serializable
    {
        private static final long serialVersionUID = 1L;

        private final int seat;
        private final String kind;
        private final long id;
        private final SOCResourceSet give, get;

        public Reply(int seat, String kind, long id, SOCResourceSet give, SOCResourceSet get)
        {
            this.seat = seat;
            this.kind = kind;
            this.id = id;
            this.give = give.copy();
            this.get = get.copy();
        }

        public int getSeat() { return seat; }
        public String getKind() { return kind; }
        public long getId() { return id; }
        public SOCResourceSet getGive() { return give.copy(); }
        public SOCResourceSet getGet() { return get.copy(); }
    }

    private static void appendCards(StringBuilder text, SOCResourceSet cards)
    {
        for (int r = SOCResourceConstants.CLAY; r <= SOCResourceConstants.WOOD; ++r)
            text.append(sep2).append(cards.getAmount(r));
    }

    private String payload()
    {
        StringBuilder text = new StringBuilder(game).append(sep2).append(action).append(sep2).append(generation);
        if (isState())
        {
            text.append(sep2).append(owner).append(sep2).append(audienceMask).append(sep2).append(nextSeat)
                .append(sep2).append(outcome).append(sep2).append(choiceId).append(sep2).append(replies.size());
            appendCards(text, give);
            appendCards(text, get);
            for (Reply reply : replies)
            {
                text.append(sep2).append(reply.seat).append(sep2).append(reply.kind).append(sep2).append(reply.id);
                appendCards(text, reply.give);
                appendCards(text, reply.get);
            }
        } else if (CHOOSE.equals(action)) {
            text.append(sep2).append(choiceId);
        } else if (COUNTER.equals(action)) {
            appendCards(text, give);
            appendCards(text, get);
        }
        return text.toString();
    }

    @Override
    public String toCmd() { return TABLETOPTRADE + sep + payload(); }

    @Override
    public String toString() { return "SOCTabletopTrade:" + payload(); }

    /** Log entries use the same delimiter and field order as the wire protocol. */
    public static String stripAttribNames(String payload) { return payload; }

    public static SOCTabletopTrade parseDataStr(String data)
    {
        try
        {
            Tokens tokens = new Tokens(data);
            String game = tokens.next(), action = tokens.next();
            long generation = tokens.number();
            SOCTabletopTrade parsed;
            switch (action)
            {
            case STATE:
                int owner = tokens.integer(), mask = tokens.integer(), nextSeat = tokens.integer();
                String outcome = tokens.next();
                long choice = tokens.number();
                int count = tokens.integer();
                if (count < 1 || count > 3)
                    return null;
                SOCResourceSet give = tokens.cards(), get = tokens.cards();
                List<Reply> replies = new ArrayList<>();
                for (int i = 0; i < count; ++i)
                    replies.add(new Reply(tokens.integer(), tokens.next(), tokens.number(), tokens.cards(), tokens.cards()));
                parsed = state(game, generation, owner, mask, nextSeat, outcome, choice, give, get, replies);
                break;
            case ACCEPT: parsed = accept(game, generation); break;
            case DECLINE: parsed = decline(game, generation); break;
            case COUNTER: parsed = counter(game, generation, tokens.cards(), tokens.cards()); break;
            case CHOOSE: parsed = choose(game, generation, tokens.number()); break;
            case CANCEL: parsed = cancel(game, generation); break;
            case EXPIRE: parsed = expire(game, generation); break;
            default: return null;
            }
            return tokens.hasNext() ? null : parsed;
        } catch (IllegalArgumentException | IndexOutOfBoundsException error) {
            return null;
        }
    }

    private static final class Tokens
    {
        private final String[] fields;
        private int at;

        Tokens(String data) { fields = data.split(sep2, -1); }
        String next() { return fields[at++]; }
        long number() { return Long.parseLong(next()); }
        int integer() { return Integer.parseInt(next()); }
        boolean hasNext() { return at < fields.length; }
        SOCResourceSet cards()
        {
            SOCResourceSet resources = new SOCResourceSet();
            for (int r = SOCResourceConstants.CLAY; r <= SOCResourceConstants.WOOD; ++r)
            {
                int amount = integer();
                if (amount < 0 || amount > 1000)
                    throw new IllegalArgumentException("Invalid tabletop basket");
                resources.setAmount(amount, r);
            }
            return resources;
        }
    }
}
