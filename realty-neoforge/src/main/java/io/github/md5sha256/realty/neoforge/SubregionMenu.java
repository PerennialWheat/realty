package io.github.md5sha256.realty.neoforge;

import com.sk89q.worldedit.math.BlockVector3;
import io.github.md5sha256.realty.Realty;
import io.paradaux.hibernia.framework.menu.ChestScreen;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

final class SubregionMenu extends RealtyMenu {
    private final SubregionWandService.Selection selection;
    private final List<BlockVector3> points;
    private final Consumer<SubregionMenu> submit;
    private ChestScreen pending;
    private long nextPreview;
    String name = "";
    double rent;
    String duration;
    int renewals;
    int floor;
    int ceiling;
    String parent;

    SubregionMenu(ServerPlayer player, Realty realty, SubregionWandService.Selection selection,
                  List<String> choices, Consumer<SubregionMenu> submit) {
        super(player, choices);
        this.selection = selection;
        this.submit = submit;
        points = selection.points();
        floor = selection.minPointY();
        ceiling = Math.min(selection.level().getMaxBuildHeight() - 1, floor + 15);
        var defaults = realty.config().defaults();
        rent = defaults.leaseholdPrice();
        duration = defaults.leaseholdDurationSeconds() + "s";
        renewals = RealtyInputs.initialRenewals(cap());
    }

    private ExtensionCap cap() {
        return ExtensionCap.of(player.createCommandSourceStack());
    }

    boolean current(SubregionWandService.Selection current) {
        return selection == current && player.serverLevel() == selection.level() && points.equals(selection.points());
    }

    @Override
    void open() {
        parent = null;
        var menu = new ChestScreen(3, Component.literal("Create leasehold"));
        button(menu, 1, Items.NAME_TAG, "Name: " + name, "WorldGuard ID", () ->
                edit("Region name", name, s -> {
                    if (s.isBlank() || s.length() > 40 || !WorldGuardBridge.isValidId(s))
                        throw new IllegalArgumentException();
                    name = s;
                }));
        button(menu, 3, Items.GOLD_INGOT, "Rent: " + rent, "Price per term", () ->
                edit("Rent", String.valueOf(rent), s -> {
                    double amount = RealtyInputs.price(s);
                    if (amount <= 0) throw new IllegalArgumentException();
                    rent = amount;
                }));
        button(menu, 5, Items.CLOCK, "Term: " + duration, "Examples: 30d, 2w, 12h", () ->
                edit("Lease term", duration, s -> {
                    RealtyCommandSupport.parseDurationSeconds(s);
                    duration = s;
                }));
        var currentCap = cap();
        if (currentCap instanceof ExtensionCap.AtMost(int max) && (renewals < 0 || renewals > max))
            renewals = RealtyInputs.initialRenewals(currentCap);
        String limit = currentCap instanceof ExtensionCap.AtMost(int max) ? "Up to " + max : "-1 for unlimited";
        button(menu, 7, Items.REPEATER, "Renewals: " + renewals, limit, () ->
                edit("Max renewals", String.valueOf(renewals), s -> {
                    int count = Integer.parseInt(s);
                    if (count < -1 || cap() instanceof ExtensionCap.AtMost(int max) && (count < 0 || count > max)) throw new IllegalArgumentException();
                    renewals = count;
                }));
        button(menu, 10, Items.STONE, "Floor Y: " + floor, "Inclusive", () ->
                edit("Floor Y", String.valueOf(floor), s -> floor = height(s)));
        button(menu, 12, Items.GLASS, "Ceiling Y: " + ceiling, "Inclusive", () ->
                edit("Ceiling Y", String.valueOf(ceiling), s -> ceiling = height(s)));
        button(menu, 14, Items.BOOK, "Tags: " + tags.size(), "Select allowed tags", () -> pickTags(0, false));
        button(menu, 16, Items.ENDER_EYE, "Preview", "Mark floor and roof edges", this::preview);
        button(menu, 22, Items.MAP, "Review", "Check eligible parent plots", () -> {
            if (name.isBlank() || ceiling < floor) {
                error("Enter a region name and check floor and ceiling.");
                return;
            }
            if (pending == menu) return;
            pending = menu;
            submit.accept(this);
        });
        show(menu);
    }

    private int height(String text) {
        int y = Integer.parseInt(text);
        if (y < selection.level().getMinBuildHeight() || y >= selection.level().getMaxBuildHeight())
            throw new IllegalArgumentException();
        return y;
    }

    void retry() {
        if (parent == null ? pending.active(player) : player.containerMenu == player.inventoryMenu)
            open();
    }

    void review(List<String> parents, int index) {
        if (parent == null && !pending.active(player)) return;
        parent = parents.get(index);
        var menu = new ChestScreen(3, Component.literal("Review leasehold"));
        button(menu, 10, Items.WRITABLE_BOOK, "Edit " + name, "Y " + floor + " to " + ceiling, this::open);
        button(menu, 12, Items.OAK_DOOR, "Parent: " + parent, "Cycle eligible plots (" + parents.size() + ")",
                () -> review(parents, (index + 1) % parents.size()));
        button(menu, 14, Items.PAPER, rent + " / " + duration, "Renewals: " + renewals + "  Tags: " + tags.size(),
                this::open);
        button(menu, 16, Items.LIME_CONCRETE, "Create " + name, "Confirm leasehold", () -> {
            // Retire this container before queueing work so a second click cannot submit again.
            menu.close();
            submit.accept(this);
        });
        show(menu);
    }

    private void preview() {
        if (player.serverLevel() != selection.level() || ceiling < floor || player.tickCount < nextPreview) return;
        nextPreview = player.tickCount + 20;
        var outline = points;
        if (points.size() == 2) {
            var a = points.getFirst();
            var b = points.getLast();
            outline = List.of(a, BlockVector3.at(a.x(), 0, b.z()), b, BlockVector3.at(b.x(), 0, a.z()));
        }
        int steps = Math.max(1, 96 / outline.size());
        for (int i = 0; i < Math.min(96, outline.size()); i++) {
            var a = outline.get(i);
            var b = outline.get((i + 1) % outline.size());
            for (int j = 0; j < steps; j++) {
                double fraction = (double) j / steps;
                double x = a.x() + 0.5 + (b.x() - a.x()) * fraction;
                double z = a.z() + 0.5 + (b.z() - a.z()) * fraction;
                for (int y : new int[]{floor, ceiling + 1})
                    selection.level().sendParticles(player, ParticleTypes.END_ROD, true, x, y, z, 1, 0, 0, 0, 0);
            }
        }
    }
}
