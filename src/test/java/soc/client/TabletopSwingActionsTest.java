// SPDX-License-Identifier: GPL-3.0-or-later
package soc.client;

import java.awt.Color;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import soc.game.SOCGame;
import soc.game.SOCPlayer;
import soc.game.SOCResourceSet;
import soc.game.SOCTradeOffer;
import soc.message.SOCMessage;
import soc.message.SOCTabletopTrade;

/** Headless replay of the compiled Swing listener bodies. The real sender's serialized output is recorded. */
public final class TabletopSwingActionsTest
{
    private static final SOCResourceSet ORE = new SOCResourceSet(0, 1, 0, 0, 0, 0);
    private static final SOCResourceSet WOOD = new SOCResourceSet(0, 0, 0, 0, 1, 0);
    private static final SOCResourceSet WOOD_TWO = new SOCResourceSet(0, 0, 0, 0, 2, 0);

    private static final class Sender extends GameMessageSender
    {
        final List<SOCTabletopTrade> actions = new ArrayList<>();

        Sender(SOCPlayerClient client)
        {
            super(client, Collections.emptyMap());
        }

        @Override
        public synchronized boolean put(String command, boolean practice)
        {
            check(practice, "Every opt-in action uses the private local connection");
            actions.add((SOCTabletopTrade) SOCMessage.toMsg(command));
            return true;
        }
    }

    /** Drawing/layout seams only. The concrete inherited click methods stay unchanged. */
    private static final class Hand extends SOCHandPanel
    {
        Hand(SOCPlayerInterface owner, SOCPlayer player) { super(owner, player); }
        @Override public void offerCounterOfferVisibleChanged(boolean counterVisible) { }
        @Override public void repaint() { }
        @Override public void validate() { }
    }

    private static final class Panel extends TradePanel
    {
        SOCResourceSet gives, gets;
        boolean visible;
        Panel() { super(null, null, false, false, null, null, null, 1); }
        @Override public boolean canPlayerGiveTradeResources() { return true; }
        @Override public SOCResourceSet[] getTradeResources() { return new SOCResourceSet[] {gives, gets}; }
        @Override public void setVisible(boolean shown) { visible = shown; }
        @Override public boolean isVisible() { return visible; }
        @Override public void setButtonRowVisible(boolean visible, boolean clearCounter) { }
        @Override public void setTradeOffer(SOCTradeOffer offer) { }
        @Override public void setTradeResources(SOCResourceSet give, SOCResourceSet get) { }
    }

    private static void check(boolean condition, String reason)
    {
        if (!condition)
            throw new AssertionError(reason);
    }

    /** Allocate only the parts that the actual callback needs, avoiding a macOS window or audio device. */
    private static <T> T offscreen(Class<T> kind) throws Exception
    {
        Class<?> type = Class.forName("sun.misc.Unsafe");
        Field field = type.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return kind.cast(type.getMethod("allocateInstance", Class.class).invoke(field.get(null), kind));
    }

    private static void set(Class<?> owner, Object instance, String name, Object value) throws Exception
    {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }

    private static void click(String label, ActionListener listener)
    {
        JButton button = new JButton(label);
        button.addActionListener(listener);
        button.doClick(0);
    }

    private static void call(Method method, Object receiver, Object... args)
    {
        try
        {
            method.setAccessible(true);
            method.invoke(receiver, args);
        }
        catch (ReflectiveOperationException error)
        {
            throw new AssertionError(error);
        }
    }

    private static SOCTabletopTrade update(SOCGame game, long generation, long original, long revised)
    {
        return SOCTabletopTrade.state(game.getName(), generation, 0, 6, 0, "open", 0, ORE, WOOD,
            Arrays.asList(new SOCTabletopTrade.Reply(1, "willing", original, ORE, WOOD),
                new SOCTabletopTrade.Reply(2, "counter", revised, ORE, WOOD_TWO)));
    }

    private static SOCTabletopTrade pending(SOCGame game, long generation)
    {
        SOCResourceSet zero = new SOCResourceSet();
        return SOCTabletopTrade.state(game.getName(), generation, 0, 6, 1, "open", 0, ORE, WOOD,
            Arrays.asList(new SOCTabletopTrade.Reply(1, "pending", 0, zero, zero),
                new SOCTabletopTrade.Reply(2, "pending", 0, zero, zero)));
    }

    private static void checkAction(Sender sender, String action, long generation, long choiceId)
    {
        check(sender.actions.size() == 1, "A click submits a single command");
        SOCTabletopTrade recorded = sender.actions.remove(0);
        check(recorded.getAction().equals(action) && recorded.getGeneration() == generation
            && recorded.getChoiceId() == choiceId, "Wrong action/price/generation: " + recorded.toCmd());
    }

    private static void buyer(SOCGame game, Sender sender) throws Exception
    {
        TabletopTradeDialog dialog = offscreen(TabletopTradeDialog.class);
        set(TabletopTradeDialog.class, dialog, "game", game);
        set(TabletopTradeDialog.class, dialog, "sender", sender);
        Method choose = TabletopTradeDialog.class.getDeclaredMethod("lambda$update$0",
            SOCTabletopTrade.class, SOCTabletopTrade.Reply.class, ActionEvent.class);
        Method cancel = TabletopTradeDialog.class.getDeclaredMethod("lambda$update$1",
            SOCTabletopTrade.class, ActionEvent.class);
        SOCTabletopTrade old = update(game, 10, 11, 12), current = update(game, 20, 21, 22);
        set(TabletopTradeDialog.class, dialog, "current", current);
        click("Original", event -> call(choose, dialog, current, current.getReplies().get(0), event));
        checkAction(sender, "choose", 20, 21);
        click("Counteroffer", event -> call(choose, dialog, current, current.getReplies().get(1), event));
        checkAction(sender, "choose", 20, 22);
        click("Withdraw", event -> call(cancel, dialog, current, event));
        checkAction(sender, "cancel", 20, 0);
        click("Old price listener", event -> call(choose, dialog, old, old.getReplies().get(1), event));
        checkAction(sender, "choose", 10, 12);
        click("Old withdraw listener", event -> call(cancel, dialog, old, event));
        checkAction(sender, "cancel", 10, 0);
    }

    private static void seller(SOCGame game, Sender sender) throws Exception
    {
        SOCPlayerInterface pi = offscreen(SOCPlayerInterface.class);
        set(SOCPlayerInterface.class, pi, "game", game);
        set(SOCPlayerInterface.class, pi, "clientHandPlayerNum", 1);
        Hand hand = offscreen(Hand.class);
        set(SOCHandPanel.class, hand, "game", game);
        set(SOCHandPanel.class, hand, "playerInterface", pi);
        set(SOCHandPanel.class, hand, "messageSender", sender);
        set(SOCHandPanel.class, hand, "faceImg", offscreen(SOCFaceButton.class));
        Panel invitation = offscreen(Panel.class);
        invitation.visible = true;
        set(SOCHandPanel.class, hand, "offerPanel", invitation);
        Panel price = offscreen(Panel.class);
        price.gives = WOOD_TWO;
        price.gets = ORE;
        set(SOCHandPanel.class, hand, "counterOfferPanel", price);
        set(SOCHandPanel.class, hand, "messagePanel", new MessagePanel(Color.LIGHT_GRAY, 1));
        SOCTradeOffer displayed = new SOCTradeOffer(game.getName(), 0, new boolean[] {false, true, true, false}, ORE, WOOD);
        sender.updateTabletopTrade(game, pending(game, 10));
        long displayedGeneration = sender.tabletopGeneration(game, displayed);
        check(displayedGeneration == 10, "Visible original is bound to exact typed terms and audience");
        set(SOCHandPanel.class, hand, "displayedTabletopOffer", displayedGeneration);
        click("Accept", event -> hand.clickOfferAcceptButton());
        checkAction(sender, "accept", 10, 0);
        invitation.visible = true;
        click("Decline", event -> hand.clickOfferRejectButton());
        checkAction(sender, "decline", 10, 0);

        click("Counter", event -> hand.clickOfferCounterButton());
        sender.updateTabletopTrade(game, pending(game, 20));
        set(SOCHandPanel.class, hand, "displayedTabletopOffer", sender.tabletopGeneration(game, displayed));
        hand.dismissTabletopResponse(10);
        check(price.visible, "An old acknowledgement must preserve the new panel and its bound draft until send");
        Method submit = SOCHandPanel.class.getDeclaredMethod("clickCounterOfferSendButton");
        click("Send old draft", event -> call(submit, hand));
        check(sender.actions.size() == 1 && sender.actions.get(0).getGive().equals(WOOD_TWO)
            && sender.actions.get(0).getGet().equals(ORE), "Typed counter must be seller-oriented on ingress");
        checkAction(sender, "counter", 10, 0);
        invitation.visible = true;
        click("Counter on latest", event -> hand.clickOfferCounterButton());
        click("Send latest draft", event -> call(submit, hand));
        checkAction(sender, "counter", 20, 0);

        // Seller 1 timed out while seller 2 is willing, so the buyer still has a live menu.
        SOCResourceSet zero = new SOCResourceSet();
        SOCTabletopTrade timed = SOCTabletopTrade.state(game.getName(), 20, 0, 6, 0, "open", 0, ORE, WOOD,
            Arrays.asList(new SOCTabletopTrade.Reply(1, "declined", 0, zero, zero),
                new SOCTabletopTrade.Reply(2, "willing", 21, ORE, WOOD)));
        invitation.visible = true;
        click("Open pending counter", event -> hand.clickOfferCounterButton());
        sender.updateTabletopTrade(game, timed);
        check(sender.tabletopAnswered(game, 20, 1), "Authoritative timeout already closed seller's reply");
        click("Late submit before repaint", event -> call(submit, hand));
        check(sender.actions.isEmpty(), "A timed out seller cannot send a second response");
        invitation.visible = true;
        price.visible = true;
        hand.dismissTabletopResponse(20);
        check(!invitation.visible && !price.visible, "Authoritative timeout hides original controls and old draft");

        SOCTradeOffer changed = new SOCTradeOffer(game.getName(), 0, displayed.getTo(), ORE, WOOD_TWO);
        set(SOCHandPanel.class, hand, "displayedTabletopOffer", sender.tabletopGeneration(game, changed));
        click("Unbound original", event -> hand.clickOfferAcceptButton());
        check(sender.actions.isEmpty(), "Unbound original cannot emit an ambiguous legacy acceptance");
    }

    public static void main(String[] args) throws Exception
    {
        SwingUtilities.invokeAndWait(() -> {
            try
            {
                System.setProperty("jsettlers.tabletopPractice", "true");
                SOCGame game = new SOCGame("tabletop Swing fixture");
                game.isPractice = true;
                for (int i = 0; i < 4; ++i)
                    game.addPlayer("seat " + i, i);
                game.setCurrentPlayerNumber(0);
                game.setGameState(SOCGame.PLAY1);
                game.getPlayer(1).getResources().add(WOOD_TWO);
                Sender sender = new Sender(new SOCPlayerClient());
                buyer(game, sender);
                seller(game, sender);
                System.out.println("Tabletop Swing listener and sender fixture passed.");
            }
            catch (Exception error)
            {
                throw new AssertionError(error);
            }
        });
    }
}
