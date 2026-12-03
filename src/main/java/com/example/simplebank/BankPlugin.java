package com.example.simplebank;

import io.papermc.paper.scoreboard.numbers.NumberFormat;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class BankPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    private static final int BLOCK_VALUE = 9; // 다이아 블록 1개 = 9달러

    private final Map<UUID, Long> balances = new HashMap<>();
    private File dataFile;
    private Objective objective;

    /** GUI 식별용 홀더 */
    private static class DepositHolder implements InventoryHolder {
        Inventory inv;
        @Override public @NotNull Inventory getInventory() { return inv; }
    }

    private static class WithdrawHolder implements InventoryHolder {
        Inventory inv;
        @Override public @NotNull Inventory getInventory() { return inv; }
    }

    @Override
    public void onEnable() {
        loadData();

        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        objective = board.getObjective("bank");
        if (objective != null) objective.unregister();
        objective = board.registerNewObjective("bank", Criteria.DUMMY, Component.empty());
        objective.setDisplaySlot(DisplaySlot.BELOW_NAME);

        getCommand("bank").setExecutor(this);
        getCommand("bank").setTabCompleter(this);
        Bukkit.getPluginManager().registerEvents(this, this);

        for (Player p : Bukkit.getOnlinePlayers()) updateDisplay(p);
    }

    @Override
    public void onDisable() {
        // 서버 종료 시 입금창이 열려 있으면 직접 처리 (아이템 증발 방지)
        for (Player p : Bukkit.getOnlinePlayers()) {
            Inventory top = p.getOpenInventory().getTopInventory();
            if (top.getHolder() instanceof DepositHolder) processDeposit(p, top);
        }
        saveData();
        if (objective != null) objective.unregister();
    }

    // ================= 명령어 =================
    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command cmd,
                             @NotNull String label, @NotNull String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("플레이어만 사용할 수 있습니다.");
            return true;
        }
        String sub = args.length >= 1 ? args[0] : "";

        if (sub.equalsIgnoreCase("deposit") || sub.equals("입금")) {
            openDepositGui(p);

        } else if (sub.equalsIgnoreCase("withdraw") || sub.equals("출금")) {
            if (args.length == 1) {
                openWithdrawGui(p);
            } else if (args[1].equalsIgnoreCase("all") || args[1].equals("전부")) {
                withdraw(p, getBalance(p));
            } else {
                try {
                    withdraw(p, Long.parseLong(args[1].replace(",", "")));
                } catch (NumberFormatException ex) {
                    p.sendMessage(Component.text("숫자를 입력해 주세요. 예) /은행 출금 100", NamedTextColor.RED));
                }
            }

        } else if (sub.equalsIgnoreCase("balance") || sub.equals("잔고")) {
            p.sendMessage(Component.text("잔고: $" + String.format("%,d", getBalance(p)), NamedTextColor.GREEN));

        } else {
            p.sendMessage(Component.text(
                    "/은행 입금, /은행 출금 [금액|전부], /은행 잔고", NamedTextColor.YELLOW));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender s, @NotNull Command c,
                                      @NotNull String a, @NotNull String[] args) {
        if (args.length == 1) return List.of("deposit", "withdraw", "balance", "입금", "출금", "잔고");
        if (args.length == 2 && (args[0].equalsIgnoreCase("withdraw") || args[0].equals("출금")))
            return List.of("전부", "1", "10", "100");
        return List.of();
    }

    // ================= 입금 GUI =================
    private void openDepositGui(Player p) {
        DepositHolder holder = new DepositHolder();
        Inventory inv = Bukkit.createInventory(holder, 27, Component.text("은행 입금"));
        holder.inv = inv;

        ItemStack pane = named(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), List.of());
        for (int i = 0; i < 9; i++) inv.setItem(i, pane);

        inv.setItem(4, named(Material.DIAMOND,
                Component.text("1달러 = 1다이아", NamedTextColor.AQUA),
                List.of(Component.text("다이아 블록 1개 = 9달러", NamedTextColor.AQUA),
                        Component.text("아래 공간에 넣어주세요", NamedTextColor.GRAY),
                        Component.text("창을 닫으면 입금됩니다", NamedTextColor.GRAY))));

        p.openInventory(inv);
    }

    @EventHandler
    public void onDepositClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof DepositHolder)) return;
        // 맨 윗줄(0~8) 클릭 금지
        if (e.getClickedInventory() == e.getView().getTopInventory() && e.getSlot() < 9) {
            e.setCancelled(true);
        }
        if (e.getAction() == InventoryAction.COLLECT_TO_CURSOR) e.setCancelled(true);
    }

    @EventHandler
    public void onDepositDrag(InventoryDragEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof DepositHolder)) return;
        for (int slot : e.getRawSlots()) {
            if (slot < 9) { e.setCancelled(true); return; }
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof DepositHolder)) return;
        processDeposit((Player) e.getPlayer(), e.getInventory());
    }

    /** 입금창 안의 다이아/다이아 블록을 정산하고, 나머지 아이템은 돌려준다. */
    private void processDeposit(Player p, Inventory inv) {
        long diamonds = 0, blocks = 0;
        for (int i = 9; i < inv.getSize(); i++) {
            ItemStack item = inv.getItem(i);
            if (item == null || item.getType() == Material.AIR) continue;

            switch (item.getType()) {
                case DIAMOND -> diamonds += item.getAmount();
                case DIAMOND_BLOCK -> blocks += item.getAmount();
                default -> p.getInventory().addItem(item).values()
                        .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
            }
            inv.setItem(i, null); // 비워두면 두 번 호출돼도 중복 입금 안 됨
        }

        long total = diamonds + blocks * BLOCK_VALUE;
        if (total > 0) {
            balances.merge(p.getUniqueId(), total, Long::sum);
            saveData();
            updateDisplay(p);
            p.sendMessage(Component.text("입금 완료! 다이아 " + diamonds + "개, 다이아 블록 " + blocks
                    + "개 (+$" + String.format("%,d", total) + ")", NamedTextColor.GREEN));
        }
    }

    // ================= 출금 =================
    private void openWithdrawGui(Player p) {
        WithdrawHolder holder = new WithdrawHolder();
        Inventory inv = Bukkit.createInventory(holder, 27, Component.text("은행 출금"));
        holder.inv = inv;
        fillWithdrawGui(inv, p);
        p.openInventory(inv);
    }

    private void fillWithdrawGui(Inventory inv, Player p) {
        ItemStack pane = named(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), List.of());
        for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, pane);

        inv.setItem(4, named(Material.EMERALD,
                Component.text("잔고: $" + String.format("%,d", getBalance(p)), NamedTextColor.GREEN),
                List.of(Component.text("1달러 = 1다이아, 9달러 = 다이아 블록 1개", NamedTextColor.GRAY))));

        inv.setItem(10, withdrawButton(Material.DIAMOND, 1));
        inv.setItem(11, withdrawButton(Material.DIAMOND, 10));
        inv.setItem(12, withdrawButton(Material.DIAMOND_BLOCK, 100));
        inv.setItem(13, withdrawButton(Material.DIAMOND_BLOCK, 1000));
        inv.setItem(15, named(Material.CHEST,
                Component.text("전부 출금", NamedTextColor.GOLD),
                List.of(Component.text("클릭: 잔고 전부 출금", NamedTextColor.GRAY))));
    }

    private ItemStack withdrawButton(Material mat, long amount) {
        return named(mat,
                Component.text("$" + String.format("%,d", amount) + " 출금", NamedTextColor.AQUA),
                List.of(Component.text("클릭하여 출금", NamedTextColor.GRAY)));
    }

    @EventHandler
    public void onWithdrawClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof WithdrawHolder)) return;
        e.setCancelled(true); // 출금창은 아이템을 꺼내거나 넣을 수 없음

        if (e.getClickedInventory() != top) return;
        if (!(e.getWhoClicked() instanceof Player p)) return;

        long amount = switch (e.getSlot()) {
            case 10 -> 1;
            case 11 -> 10;
            case 12 -> 100;
            case 13 -> 1000;
            case 15 -> getBalance(p);
            default -> 0;
        };
        if (amount <= 0) return;

        withdraw(p, amount);
        fillWithdrawGui(top, p); // 잔고 표시 갱신
    }

    @EventHandler
    public void onWithdrawDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof WithdrawHolder) e.setCancelled(true);
    }

    private void withdraw(Player p, long amount) {
        long bal = getBalance(p);
        if (amount <= 0) {
            p.sendMessage(Component.text("1 이상의 금액을 입력해 주세요.", NamedTextColor.RED));
            return;
        }
        if (bal < amount) {
            p.sendMessage(Component.text("잔고가 부족합니다. (잔고: $" + String.format("%,d", bal) + ")",
                    NamedTextColor.RED));
            return;
        }

        long blocks = amount / BLOCK_VALUE;
        long diamonds = amount % BLOCK_VALUE;

        // 인벤토리에 못 들어간 만큼은 바닥에 버리지 않고 잔고로 되돌림
        long refund = give(p, Material.DIAMOND_BLOCK, blocks) * BLOCK_VALUE
                + give(p, Material.DIAMOND, diamonds);
        long paid = amount - refund;

        if (paid <= 0) {
            p.sendMessage(Component.text("인벤토리에 공간이 없습니다.", NamedTextColor.RED));
            return;
        }

        balances.put(p.getUniqueId(), bal - paid);
        saveData();
        updateDisplay(p);

        String msg = "출금 완료! -$" + String.format("%,d", paid);
        if (refund > 0) msg += " (인벤토리가 가득 차서 $" + String.format("%,d", refund) + "는 출금되지 않았습니다)";
        p.sendMessage(Component.text(msg, NamedTextColor.GREEN));
    }

    /** 아이템을 지급하고, 인벤토리에 못 들어간 개수를 반환 */
    private long give(Player p, Material mat, long count) {
        long notGiven = 0;
        while (count > 0) {
            int n = (int) Math.min(count, mat.getMaxStackSize());
            var rest = p.getInventory().addItem(new ItemStack(mat, n));
            count -= n;
            if (!rest.isEmpty()) {
                for (ItemStack r : rest.values()) notGiven += r.getAmount();
                notGiven += count; // 남은 것도 전부 지급 불가
                break;
            }
        }
        return notGiven;
    }

    // ================= 공통 =================
    private ItemStack named(Material mat, Component name, List<Component> lore) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(name.decoration(TextDecoration.ITALIC, false));
        if (!lore.isEmpty()) {
            meta.lore(lore.stream().map(c -> c.decoration(TextDecoration.ITALIC, false)).toList());
        }
        item.setItemMeta(meta);
        return item;
    }

    // ================= 이름표 아래 표시 =================
    private long getBalance(Player p) {
        return balances.getOrDefault(p.getUniqueId(), 0L);
    }

    private void updateDisplay(Player p) {
        Component text = Component.text("$ ", NamedTextColor.GREEN)
                .append(Component.text(format(getBalance(p)), NamedTextColor.WHITE));
        var score = objective.getScore(p.getName());
        score.setScore(0);
        score.numberFormat(NumberFormat.fixed(text));
    }

    private String format(long n) {
        if (n >= 1_000_000_000L) return trim(n / 1_000_000_000.0) + "B";
        if (n >= 1_000_000L) return trim(n / 1_000_000.0) + "M";
        if (n >= 1_000L) return trim(n / 1_000.0) + "K";
        return String.valueOf(n);
    }

    private String trim(double v) {
        double r = Math.floor(v * 10) / 10.0;
        return (r == (long) r) ? String.valueOf((long) r) : String.valueOf(r);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) { updateDisplay(e.getPlayer()); }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        objective.getScoreboard().resetScores(e.getPlayer().getName());
    }

    // ================= 저장 =================
    private void loadData() {
        dataFile = new File(getDataFolder(), "data.yml");
        if (!dataFile.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(dataFile);
        for (String key : cfg.getKeys(false)) {
            balances.put(UUID.fromString(key), cfg.getLong(key));
        }
    }

    private void saveData() {
        YamlConfiguration cfg = new YamlConfiguration();
        balances.forEach((id, bal) -> cfg.set(id.toString(), bal));
        try {
            getDataFolder().mkdirs();
            cfg.save(dataFile);
        } catch (IOException ex) {
            getLogger().severe("data.yml 저장 실패: " + ex.getMessage());
        }
    }
}
