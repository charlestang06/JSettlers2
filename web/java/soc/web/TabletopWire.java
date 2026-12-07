// SPDX-License-Identifier: GPL-3.0-only
package soc.web;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import soc.game.ResourceSet;
import soc.game.SOCGame;
import soc.game.SOCResourceSet;
import soc.message.SOCMessage;

/** Read and write the optional fork protocol without loading its classes in stock Web. */
final class TabletopWire {
    private static final String MARKET = "soc.message.SOCTabletopTrade";

    private TabletopWire() {}

    private static final class Fork {
        static final Class<?> MESSAGE = type(MARKET);
        static final Class<?> REPLY = type(MARKET + "$Reply");
        static final Method BANK = method(SOCGame.class, "getTabletopBankSnapshot");
        static final Method ENABLED = method(SOCGame.class, "isTabletopPractice");
        static final Method DISCOVERY = method(SOCGame.class, "isTabletopDiscoveryPick", ResourceSet.class);
        static final Method DISCOVERY_COUNT = method(SOCGame.class, "getTabletopDiscoveryPickCount");
        static final Method STATE = method(MESSAGE, "isState");
        static final Method GENERATION = method(MESSAGE, "getGeneration");
        static final Method OWNER = method(MESSAGE, "getOwner");
        static final Method AUDIENCE = method(MESSAGE, "getAudienceMask");
        static final Method NEXT = method(MESSAGE, "getNextSeat");
        static final Method CHOICE = method(MESSAGE, "getChoiceId");
        static final Method OUTCOME = method(MESSAGE, "getOutcome");
        static final Method GIVE = method(MESSAGE, "getGive");
        static final Method GET = method(MESSAGE, "getGet");
        static final Method REPLIES = method(MESSAGE, "getReplies");
        static final Method REPLY_SEAT = method(REPLY, "getSeat");
        static final Method REPLY_KIND = method(REPLY, "getKind");
        static final Method REPLY_ID = method(REPLY, "getId");
        static final Method REPLY_GIVE = method(REPLY, "getGive");
        static final Method REPLY_GET = method(REPLY, "getGet");
        static final Method ACCEPT = method(MESSAGE, "accept", String.class, long.class);
        static final Method DECLINE = method(MESSAGE, "decline", String.class, long.class);
        static final Method COUNTER = method(MESSAGE, "counter", String.class, long.class,
            SOCResourceSet.class, SOCResourceSet.class);
        static final Method CHOOSE = method(MESSAGE, "choose", String.class, long.class, long.class);
        static final Method CANCEL = method(MESSAGE, "cancel", String.class, long.class);
    }

    private static Class<?> type(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("Tabletop Web needs the matching JSettlers fork", e);
        }
    }

    private static Method method(Class<?> type, String name, Class<?>... args) {
        try {
            return type.getMethod(name, args);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("Missing Tabletop Web API " + type.getName() + "." + name, e);
        }
    }

    private static <T> T call(Method method, Object target, Object... args) {
        try {
            @SuppressWarnings("unchecked")
            T value = (T) method.invoke(target, args);
            return value;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read Tabletop Web API " + method.getName(), e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException)
                throw (RuntimeException) cause;
            throw new IllegalStateException("Tabletop Web API failed: " + method.getName(), cause);
        }
    }

    static boolean enabled(SOCGame game) {
        return Boolean.getBoolean("jsettlers.tabletopPractice") && TabletopWire.<Boolean>call(Fork.ENABLED, game);
    }

    static boolean isMarket(SOCMessage message) {
        return message.getClass().getName().equals(MARKET);
    }

    static int[] bank(SOCGame game, int[] resourceOrder) {
        int[] stock = call(Fork.BANK, game);
        if (stock == null) return null;
        int[] ordered = new int[resourceOrder.length];
        for (int i = 0; i < ordered.length; i++)
            ordered[i] = stock[resourceOrder[i] - 1];
        return ordered;
    }

    static int plentyCount(SOCGame game) {
        return Math.max(0, TabletopWire.<Integer>call(Fork.DISCOVERY_COUNT, game));
    }

    static boolean canPick(SOCGame game, ResourceSet pick) {
        return call(Fork.DISCOVERY, game, pick);
    }

    static Market market(SOCMessage message) {
        return (Boolean) call(Fork.STATE, message) ? new Market(message) : null;
    }

    static String respond(String game, Market market, boolean accept) {
        return command(accept ? Fork.ACCEPT : Fork.DECLINE, game, market.id);
    }

    static String counter(String game, Market market, SOCResourceSet give, SOCResourceSet get) {
        return command(Fork.COUNTER, game, market.id, give, get);
    }

    static String confirm(String game, Market market, long reply) {
        return command(Fork.CHOOSE, game, market.id, reply);
    }

    static String withdraw(String game, Market market) {
        return command(Fork.CANCEL, game, market.id);
    }

    private static String command(Method method, Object... args) {
        return ((SOCMessage) call(method, null, args)).toCmd();
    }

    static final class Market {
        final long id, choice;
        final int owner, audience, next;
        final String outcome;
        final SOCResourceSet give, get;
        final List<Reply> replies;

        Market(SOCMessage message) {
            id = call(Fork.GENERATION, message);
            choice = call(Fork.CHOICE, message);
            owner = call(Fork.OWNER, message);
            audience = call(Fork.AUDIENCE, message);
            next = call(Fork.NEXT, message);
            outcome = call(Fork.OUTCOME, message);
            give = call(Fork.GIVE, message);
            get = call(Fork.GET, message);
            List<Reply> parsed = new ArrayList<>();
            for (Object reply : TabletopWire.<List<?>>call(Fork.REPLIES, message))
                parsed.add(new Reply(reply));
            replies = List.copyOf(parsed);
        }

        boolean open() {
            return "open".equals(outcome);
        }

        boolean ready() {
            return open() && next == owner;
        }

        Reply reply(int seat) {
            for (Reply reply : replies)
                if (reply.seat == seat) return reply;
            return null;
        }
    }

    static final class Reply {
        final int seat;
        final long id;
        final String kind;
        final SOCResourceSet give, get;

        Reply(Object raw) {
            seat = call(Fork.REPLY_SEAT, raw);
            id = call(Fork.REPLY_ID, raw);
            kind = call(Fork.REPLY_KIND, raw);
            give = call(Fork.REPLY_GIVE, raw);
            get = call(Fork.REPLY_GET, raw);
        }

        boolean payable() {
            return "willing".equals(kind) || "counter".equals(kind);
        }
    }
}
