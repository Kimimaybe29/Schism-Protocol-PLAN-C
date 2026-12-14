package io.schism.planc;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import java.util.List;

/** Each entry names an existing process; never launches, authenticates, or disconnects it. */
public final class SwitchScreen extends Screen {
    private final List<Board.Peer> peers;
    private final boolean manage, commitOnRelease;
    private int selected;

    public SwitchScreen(boolean manage, boolean commitOnRelease) {
        super(Component.literal(manage ? "Schism: running instances" : "Schism: switch player"));
        this.manage = manage;
        this.commitOnRelease = commitOnRelease;
        var v = PlanC.current();
        this.peers = v == null ? List.of() : v.peers();
        if (v != null) for (int i = 0; i < peers.size(); i++)
            if (v.slot() == peers.get(i).slot()) selected = i;
        if (!manage && commitOnRelease) step(1);
    }

    public boolean commitOnRelease() { return commitOnRelease && !manage; }

    private void step(int d) {
        if (!peers.isEmpty()) selected = Math.floorMod(selected + d, peers.size());
    }

    public void commit() {
        if (!peers.isEmpty()) PlanC.request(peers.get(selected).slot());
        onClose();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public boolean keyPressed(KeyEvent e) {
        switch (e.key()) {
            case InputConstants.KEY_F6, InputConstants.KEY_RIGHT, InputConstants.KEY_DOWN -> { step(1); return true; }
            case InputConstants.KEY_LEFT, InputConstants.KEY_UP -> { step(-1); return true; }
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> { commit(); return true; }
            default -> { return super.keyPressed(e); }
        }
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g, int x, int y, float partialTick) {
        super.extractRenderState(g, x, y, partialTick);
        g.centeredText(font, getTitle(), width / 2, height / 2 - 45, 0xFFFFFFFF);
        for (int i = 0; i < peers.size(); i++) {
            var p = peers.get(i);
            String label = p.label() + "  [" + (p.slot() + 1) + "]";
            g.centeredText(font, (i == selected ? "> " : "") + label, width / 2, height / 2 - 27 + i * 11,
                    i == selected ? 0xFFFFFF55 : 0xFFDDDDDD);
        }
        g.centeredText(font, manage ? "Launch/stop externally · F6 / arrows · Enter"
                : "F6 / arrows · Enter   •   Esc", width / 2, Math.min(height - 12, height / 2 + 68), 0xFFCCCCCC);
    }
}
