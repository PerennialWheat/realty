package io.github.md5sha256.realty.neoforge;

import io.paradaux.hibernia.framework.menu.ChestLayout;
import io.paradaux.hibernia.framework.menu.ChestScreen;
import io.paradaux.hibernia.framework.menu.TextPrompt;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

/** A draft belongs only to the open screen chain. Closing it discards the draft. */
abstract class RealtyMenu {
    final ServerPlayer player;
    final Set<String> tags = new LinkedHashSet<>();
    final Set<String> excluded = new LinkedHashSet<>();
    private final List<String> choices;

    RealtyMenu(ServerPlayer player, List<String> choices) {
        this.player = player;
        this.choices = choices;
    }

    abstract void open();

    void show(ChestScreen menu) {
        menu.fill();
        menu.open(player);
    }

    static void button(ChestScreen menu, int slot, Item item, String label, String hint, Runnable action) {
        menu.set(slot, ChestScreen.named(item, Component.literal(label).withStyle(ChatFormatting.AQUA),
                List.of(Component.literal(hint).withStyle(ChatFormatting.GRAY))), p -> action.run());
    }

    void edit(String label, String value, Consumer<String> update) {
        TextPrompt.open(player, Component.literal(label), value, (p, input) -> {
            try {
                update.accept(input);
            } catch (IllegalArgumentException | ArithmeticException e) {
                error("Invalid " + label + ". Previous value kept.");
            }
            open();
        });
    }

    void error(String reason) {
        player.displayClientMessage(Component.literal(reason).withStyle(ChatFormatting.RED), false);
    }

    void pickTags(int page, boolean search) {
        var menu = new ChestScreen(4, Component.literal("Region tags / " + (page + 1)));
        for (int i = page * 27; i < Math.min(choices.size(), (page + 1) * 27); i++) {
            String tag = choices.get(i);
            boolean yes = tags.contains(tag);
            boolean no = excluded.contains(tag);
            int row = i / 9;
            int slot = 9 * (row % 3) + ChestLayout.column(i % 9, Math.min(9, choices.size() - row * 9));
            button(menu, slot, yes ? Items.LIME_DYE : no ? Items.RED_DYE : Items.GRAY_DYE,
                    (yes ? "+ " : no ? "- " : "") + tag,
                    yes && search ? "Click to exclude" : yes || no ? "Click to clear" : "Click to include", () -> {
                        if (yes) {
                            tags.remove(tag);
                            if (search) excluded.add(tag);
                        } else if (!excluded.remove(tag)) tags.add(tag);
                        pickTags(page, search);
                    });
        }
        if (page > 0) button(menu, 27, Items.ARROW, "Previous", "Earlier tags", () -> pickTags(page - 1, search));
        if (choices.size() > (page + 1) * 27)
            button(menu, 35, Items.ARROW, "Next", "More tags", () -> pickTags(page + 1, search));
        button(menu, 31, Items.LIME_CONCRETE, "Done", "Return to form", this::open);
        show(menu);
    }
}
