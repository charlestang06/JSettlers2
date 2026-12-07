// SPDX-License-Identifier: GPL-3.0-or-later
package soc.client;

import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.WindowConstants;
import soc.game.SOCGame;
import soc.game.SOCPlayer;
import soc.game.SOCResourceConstants;
import soc.game.SOCResourceSet;
import soc.message.SOCTabletopTrade;

/** The active human's original and revised choices in one live Practice panel. */
final class TabletopTradeDialog extends JDialog
{
    private static final long serialVersionUID = 1L;
    private final SOCGame game;
    private final GameMessageSender sender;
    private SOCTabletopTrade current;

    TabletopTradeDialog(SOCPlayerInterface owner)
    {
        super(owner, "Choose a trade", false);
        game = owner.getGame();
        sender = owner.getClient().getGameMessageSender();
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                if (current != null)
                    withdraw(current);
            }
        });
    }

    void update(SOCTabletopTrade state)
    {
        current = state;
        JPanel menu = new JPanel(new GridLayout(0, 1, 0, 6));
        menu.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        boolean ready = state.getNextSeat() == state.getOwner();
        menu.add(new JLabel("Original price · Give " + describe(state.getGive()) + ", receive " + describe(state.getGet())));
        menu.add(new JLabel(ready ? "Choose one payable price or withdraw." : "Waiting for replies. You can withdraw now."));
        SOCResourceSet hand = game.getPlayer(state.getOwner()).getResources();
        for (SOCTabletopTrade.Reply reply : state.getReplies())
        {
            SOCPlayer seller = game.getPlayer(reply.getSeat());
            String name = seller.getName() == null ? "Seat " + (1 + reply.getSeat()) : seller.getName();
            if (reply.getId() == 0)
            {
                menu.add(new JLabel(name + (reply.getKind().equals("pending") ? " · Waiting" : " · Declined")));
                continue;
            }
            String kind = reply.getKind().equals("counter") ? "counteroffer" : "original price";
            JButton select = new JButton(name + " · " + kind + " · Give " + describe(reply.getGive())
                + ", receive " + describe(reply.getGet()));
            boolean affordable = hand.contains(reply.getGive());
            select.setEnabled(ready && affordable);
            if (!affordable)
                select.setToolTipText("Your hand cannot pay this price.");
            select.addActionListener(event -> sender.sendTabletopTrade(game,
                SOCTabletopTrade.choose(game.getName(), state.getGeneration(), reply.getId())));
            menu.add(select);
        }
        JButton withdraw = new JButton("Withdraw offer");
        withdraw.addActionListener(event -> withdraw(state));
        menu.add(withdraw);
        setContentPane(menu);
        pack();
        if (!isVisible())
        {
            setLocationRelativeTo(getOwner());
            setVisible(true);
        }
    }

    private void withdraw(SOCTabletopTrade state)
    {
        sender.sendTabletopTrade(game, SOCTabletopTrade.cancel(game.getName(), state.getGeneration()));
    }

    static String describe(SOCResourceSet basket)
    {
        final String[] resources = {"brick", "ore", "wool", "grain", "lumber"};
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < resources.length; ++i)
        {
            int amount = basket.getAmount(SOCResourceConstants.CLAY + i);
            if (amount > 0)
                parts.add(amount + " " + resources[i]);
        }
        return String.join(", ", parts);
    }
}
