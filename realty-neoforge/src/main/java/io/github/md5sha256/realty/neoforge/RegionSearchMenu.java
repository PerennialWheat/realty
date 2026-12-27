package io.github.md5sha256.realty.neoforge;

import io.github.md5sha256.realty.api.CurrencyFormatter;
import io.github.md5sha256.realty.database.entity.OccupancyFilter;
import io.github.md5sha256.realty.database.entity.SearchResultEntity;
import io.paradaux.hibernia.framework.menu.ChestLayout;
import io.paradaux.hibernia.framework.menu.ChestScreen;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

final class RegionSearchMenu extends RealtyMenu {
    record Filter(boolean freehold, boolean leasehold, List<String> tags, List<String> excluded,
                  double min, double max, OccupancyFilter occupancy, int page) {}

    private final BiConsumer<RegionSearchMenu, Filter> search;
    private final Consumer<SearchResultEntity> info;
    private int type;
    private double min;
    private double max = Double.MAX_VALUE;
    private OccupancyFilter occupancy = OccupancyFilter.UNOCCUPIED;
    private ChestScreen loading;
    private Filter requested;

    RegionSearchMenu(ServerPlayer player, List<String> choices, BiConsumer<RegionSearchMenu, Filter> search,
                     Consumer<SearchResultEntity> info) {
        super(player, choices);
        this.search = search;
        this.info = info;
    }

    @Override
    void open() {
        var menu = new ChestScreen(3, Component.literal("Search regions"));
        button(menu, 10, Items.OAK_DOOR, List.of("Both types", "Freehold", "Leasehold").get(type),
                "Cycle property type", () -> { type = (type + 1) % 3; open(); });
        button(menu, 11, Items.GOLD_NUGGET, "Minimum: " + min, "Clear for zero",
                () -> edit("Minimum price", String.valueOf(min), s -> min = s.isEmpty() ? 0 : RealtyInputs.price(s)));
        boolean unlimited = max == Double.MAX_VALUE;
        button(menu, 12, Items.GOLD_INGOT, "Maximum: " + (unlimited ? "Any" : max), "Clear for no limit",
                () -> edit("Maximum price", unlimited ? "" : String.valueOf(max),
                        s -> max = s.isEmpty() ? Double.MAX_VALUE : RealtyInputs.price(s)));
        button(menu, 14, Items.WHITE_BED, occupancy.name(), "Cycle occupancy", () -> {
            var options = OccupancyFilter.values();
            occupancy = options[(occupancy.ordinal() + 1) % options.length];
            open();
        });
        button(menu, 15, Items.NAME_TAG, "Tags", tags.size() + " included, " + excluded.size() + " excluded",
                () -> pickTags(0, true));
        button(menu, 16, Items.SPYGLASS, "Search", "Highest price first", () -> request(menu, 1));
        show(menu);
    }

    private void request(ChestScreen menu, int page) {
        if (loading == menu) return;
        if (min > max) {
            error("Minimum price exceeds maximum.");
            return;
        }
        loading = menu;
        requested = new Filter(type != 2, type != 1, tags.isEmpty() ? null : List.copyOf(tags),
                excluded.isEmpty() ? null : List.copyOf(excluded), min, max, occupancy, page);
        search.accept(this, requested);
    }

    void results(Filter filter, int pages, List<SearchResultEntity> entries) {
        if (requested != filter || loading == null || !loading.active(player)) return;
        int page = filter.page();
        loading = null;
        var menu = new ChestScreen(3, Component.literal(entries.isEmpty() ? "No matching regions"
                : "Regions " + page + " / " + pages));
        // Ten results fit in two rows of five. Split shorter pages evenly.
        int firstRow = (entries.size() + 1) / 2;
        if (entries.size() <= 5) firstRow = entries.size();
        for (int i = 0; i < entries.size(); i++) {
            var row = entries.get(i);
            int slot = i < firstRow ? ChestLayout.column(i, firstRow)
                    : 9 + ChestLayout.column(i - firstRow, entries.size() - firstRow);
            String price = row.price() == null ? "-" : CurrencyFormatter.format(row.price());
            String term = row.durationSeconds() == null ? "" : " / " + row.durationSeconds() + "s";
            button(menu, slot, row.durationSeconds() == null ? Items.BRICKS : Items.OAK_DOOR,
                    row.worldGuardRegionId(), row.contractType() + "  " + price + term, () -> {
                        menu.close();
                        info.accept(row);
                    });
        }
        if (page > 1) button(menu, 18, Items.ARROW, "Previous", "Earlier results", () -> request(menu, page - 1));
        button(menu, 22, Items.COMPASS, "Filters", "Adjust search", this::open);
        if (page < pages) button(menu, 26, Items.ARROW, "Next", "More results", () -> request(menu, page + 1));
        show(menu);
    }
}
