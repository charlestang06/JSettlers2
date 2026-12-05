// SPDX-License-Identifier: GPL-3.0-only
package soc.web;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Callable;
import soc.game.SOCGame;
import soc.game.SOCPlayer;
import soc.game.SOCTradeOffer;
import soc.message.SOCAcceptOffer;
import soc.message.SOCMessageForGame;
import soc.message.SOCRejectOffer;
import soc.server.GameMessageHandler;
import soc.server.SOCGameHandler;
import soc.server.SOCGameMessageHandler;
import soc.server.SOCServer;
import soc.server.genericServer.Connection;

/** Defers acceptance of web players' offers until the proposing player picks a partner. */
public final class TradeConfirmation extends SOCGameHandler {
    private final SOCServer server;
    private final Set<String> browserSeats = ConcurrentHashMap.newKeySet();
    private final ConcurrentMap<String, ConcurrentMap<Integer, Reply>> pending = new ConcurrentHashMap<>();
    private long sequence;  // JSettlers inbound queue only

    private final SOCGameMessageHandler nativeHandler;

    TradeConfirmation(SOCServer server) {
        super(server);
        this.server = server;
        nativeHandler = new SOCGameMessageHandler(server, this);
    }

    @Override
    public GameMessageHandler getMessageHandler() {
        return this::dispatch;
    }

    void register(String game, String name) {
        browserSeats.add(game + "/" + name);
    }

    void unregister(String game, String name) {
        browserSeats.remove(game + "/" + name);
        server.inQueue.post(() -> {
            SOCGame active = server.getGame(game);
            if (active == null) pending.remove(game);
            else prune(active);
        });
    }

    boolean requiresConfirmation(String game, String name) {
        return browserSeats.contains(game + "/" + name);
    }

    List<Reply> replies(String game) {
        ConcurrentMap<Integer, Reply> replies = pending.get(game);
        return replies == null ? List.of() : new ArrayList<>(replies.values());
    }

    private boolean dispatch(SOCGame game, SOCMessageForGame message, Connection connection) throws Exception {
        prune(game);
        if (message instanceof SOCAcceptOffer) {
            SOCAcceptOffer accept = (SOCAcceptOffer) message;
            int from = accept.getOfferingNumber();
            if (from >= 0 && from < game.maxPlayers) {
                SOCPlayer proposer = game.getPlayer(from);
                SOCPlayer partner = game.getPlayer(connection.getData());
                if (partner != null && requiresConfirmation(game.getName(), proposer.getName())) {
                    stage(game, proposer, partner, connection);
                    return true;
                }
            }
        }
        if (message instanceof SOCRejectOffer) {
            SOCPlayer partner = game.getPlayer(connection.getData());
            ConcurrentMap<Integer, Reply> replies = pending.get(game.getName());
            if (partner != null && replies != null)
                replies.values().removeIf(reply -> reply.partner == partner.getPlayerNumber());
        }
        boolean handled = nativeHandler.dispatch(game, message, connection);
        prune(game);
        return handled;
    }

    private void stage(SOCGame game, SOCPlayer proposer, SOCPlayer partner, Connection connection) {
        int from = proposer.getPlayerNumber();
        int to = partner.getPlayerNumber();
        SOCTradeOffer offer = proposer.getCurrentOffer();
        if (offer == null || from == to || !offer.getTo()[to] || !game.canMakeTrade(from, to)) {
            connection.put(new SOCRejectOffer(game.getName(), to, SOCRejectOffer.REASON_CANNOT_MAKE_TRADE));
            return;
        }
        int key = from * game.maxPlayers + to;
        pending.computeIfAbsent(game.getName(), name -> new ConcurrentHashMap<>())
                .computeIfAbsent(key, ignored -> new Reply(++sequence, game.getTurnCount(), proposer, partner, offer));
    }

    private void prune(SOCGame game) {
        ConcurrentMap<Integer, Reply> replies = pending.get(game.getName());
        if (replies == null) return;
        replies.values().removeIf(reply -> !isCurrent(game, reply));
        if (replies.isEmpty()) pending.remove(game.getName(), replies);
    }

    private boolean isCurrent(SOCGame game, Reply reply) {
        SOCPlayer from = game.getPlayer(reply.proposer);
        SOCPlayer to = game.getPlayer(reply.partner);
        return game.getTurnCount() == reply.turn && from.getCurrentOffer() == reply.offer
                && reply.proposerName.equals(from.getName()) && reply.partnerName.equals(to.getName())
                && requiresConfirmation(game.getName(), from.getName())
                && server.getConnection(reply.partnerName) != null
                && game.canMakeTrade(reply.proposer, reply.partner);
    }

    void accept(String gameName, String partnerName, SOCTradeOffer expected) throws Exception {
        boolean accepted = onServer(() -> {
            SOCGame game = server.getGame(gameName);
            if (game == null) return false;
            Connection connection = server.getConnection(partnerName);
            SOCPlayer partner = game.getPlayer(partnerName);
            int from = expected.getFrom();
            SOCPlayer proposer = game.getPlayer(from);
            if (connection == null || partner == null || !expected.equals(proposer.getCurrentOffer())) return false;
            int to = partner.getPlayerNumber();
            if (from == to || !expected.getTo()[to] || !game.canMakeTrade(from, to)) return false;
            dispatch(game, new SOCAcceptOffer(gameName, to, from), connection);
            return true;
        });
        if (!accepted)
            throw new IllegalArgumentException("That offer has changed or is no longer available.");
    }

    void confirm(String gameName, String proposerName, long replyId) throws Exception {
        if (!onServer(() -> confirmOnServer(gameName, proposerName, replyId)))
            throw new IllegalArgumentException("That acceptance has expired. Make a new offer.");
    }

    private boolean onServer(Callable<Boolean> action) throws Exception {
        CompletableFuture<Boolean> completed = new CompletableFuture<>();
        server.inQueue.post(() -> {
            if (completed.isCancelled()) return;
            try {
                completed.complete(action.call());
            } catch (Exception e) {
                completed.completeExceptionally(e);
            }
        });
        try {
            return completed.get(3, TimeUnit.SECONDS);
        } finally {
            completed.cancel(false);
        }
    }

    private boolean confirmOnServer(String gameName, String proposerName, long replyId) throws Exception {
        SOCGame game = server.getGame(gameName);
        if (game == null) return false;
        prune(game);
        for (Reply reply : replies(gameName)) {
            if (reply.id != replyId || !reply.proposerName.equals(proposerName)) continue;
            Connection partner = server.getConnection(reply.partnerName);
            if (partner == null) return false;
            // Feed the accepting player's original action through the native final trade path.
            nativeHandler.dispatch(game, new SOCAcceptOffer(gameName, reply.partner, reply.proposer), partner);
            prune(game);
            return game.getPlayer(reply.proposer).getCurrentOffer() != reply.offer;
        }
        return false;
    }

    static final class Reply {
        final long id;
        final int turn, proposer, partner;
        final String proposerName, partnerName;
        final SOCTradeOffer offer;

        Reply(long id, int turn, SOCPlayer proposer, SOCPlayer partner, SOCTradeOffer offer) {
            this.id = id;
            this.turn = turn;
            this.proposer = proposer.getPlayerNumber();
            this.partner = partner.getPlayerNumber();
            this.proposerName = proposer.getName();
            this.partnerName = partner.getName();
            this.offer = offer;
        }
    }

    public static final class Server extends SOCServer {
        private TradeConfirmation confirmations;

        Server(String socket, java.util.Properties properties) {
            super(socket, properties);
        }

        @Override
        protected SOCGameHandler buildGameHandler() {
            confirmations = new TradeConfirmation(this);
            return confirmations;
        }

        TradeConfirmation confirmations() {
            return confirmations;
        }
    }
}
