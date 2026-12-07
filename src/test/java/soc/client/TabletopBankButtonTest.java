package soc.client;

import javax.swing.JButton;
import soc.game.SOCGame;

/** Inspect the current public bank from the same Swing control a human uses. */
public final class TabletopBankButtonTest
{
    public static void main(String[] args)
    {
        System.setProperty("jsettlers.tabletopPractice", "true");
        SOCGame game = new SOCGame("local");
        game.isPractice = true;
        JButton bank = SOCHandPanel.createBankButton(game);
        bank.setToolTipText("Trade with bank");
        if (! "Trade with bank".equals(bank.getToolTipText()))
            throw new AssertionError("Missing initial bank must leave the ordinary tooltip available");
        game.setTabletopBankSnapshot(new int[]{19, 17, 0, 1, 11});
        if (! bank.getToolTipText().equals("Bank stock: 19 brick, 17 ore, 0 wool, 1 grain, 11 lumber."))
            throw new AssertionError("Bank button must show all resources in the server's order");
        game.setTabletopBankSnapshot(new int[]{0, 3, 6, 12, 18});
        if (! bank.getToolTipText().equals("Bank stock: 0 brick, 3 ore, 6 wool, 12 grain, 18 lumber."))
            throw new AssertionError("Bank button must read the live snapshot");
    }
}
