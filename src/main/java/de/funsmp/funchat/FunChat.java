package de.funsmp.funchat;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class FunChat extends JavaPlugin implements Listener, TabExecutor {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private final Map<UUID, Set<UUID>> ignored = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> lastReply = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastChat = new ConcurrentHashMap<>();
    private final Map<UUID, String> lastText = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastTextAt = new ConcurrentHashMap<>();
    private final Set<UUID> socialSpy = ConcurrentHashMap.newKeySet();
    private final AtomicLong lastGlobalChat = new AtomicLong();
    private Connection database;
    private volatile boolean chatMuted;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResource("messages.yml", false);
        try {
            File file = new File(getDataFolder(), "data.db");
            if (!getDataFolder().exists() && !getDataFolder().mkdirs()) throw new IllegalStateException("Could not create plugin data folder");
            database = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
            try (var statement = database.createStatement()) {
                statement.executeUpdate("CREATE TABLE IF NOT EXISTS ignores (owner_uuid TEXT NOT NULL, target_uuid TEXT NOT NULL, target_name TEXT NOT NULL, PRIMARY KEY(owner_uuid, target_uuid))");
            }
        } catch (Exception exception) {
            getLogger().severe("Could not initialize SQLite: " + exception.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) loadIgnoreCache(player.getUniqueId());
        getServer().getPluginManager().registerEvents(this, this);
        for (String name : List.of("chat", "msg", "reply", "ignore", "unignore", "ignorelist", "socialspy")) {
            if (getCommand(name) != null) {
                getCommand(name).setExecutor(this);
                getCommand(name).setTabCompleter(this);
            }
        }
        getLogger().info("FunChat enabled.");
    }

    @Override
    public void onDisable() {
        if (database != null) {
            try { database.close(); } catch (SQLException exception) { getLogger().warning("Could not close SQLite: " + exception.getMessage()); }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        loadIgnoreCache(event.getPlayer().getUniqueId());
    }

    private synchronized void loadIgnoreCache(UUID owner) {
        Set<UUID> values = ConcurrentHashMap.newKeySet();
        try (PreparedStatement query = database.prepareStatement("SELECT target_uuid FROM ignores WHERE owner_uuid = ?")) {
            query.setString(1, owner.toString());
            try (ResultSet result = query.executeQuery()) {
                while (result.next()) values.add(UUID.fromString(result.getString(1)));
            }
            ignored.put(owner, values);
        } catch (SQLException exception) {
            getLogger().warning("Could not load ignore list for " + owner + ": " + exception.getMessage());
            ignored.putIfAbsent(owner, values);
        }
    }

    private synchronized void addIgnore(UUID owner, UUID target, String name) throws SQLException {
        try (PreparedStatement statement = database.prepareStatement("INSERT OR IGNORE INTO ignores(owner_uuid,target_uuid,target_name) VALUES(?,?,?)")) {
            statement.setString(1, owner.toString()); statement.setString(2, target.toString()); statement.setString(3, name);
            statement.executeUpdate();
        }
        ignored.computeIfAbsent(owner, key -> ConcurrentHashMap.newKeySet()).add(target);
    }

    private synchronized void removeIgnore(UUID owner, UUID target) throws SQLException {
        try (PreparedStatement statement = database.prepareStatement("DELETE FROM ignores WHERE owner_uuid=? AND target_uuid=?")) {
            statement.setString(1, owner.toString()); statement.setString(2, target.toString()); statement.executeUpdate();
        }
        ignored.computeIfAbsent(owner, key -> ConcurrentHashMap.newKeySet()).remove(target);
    }

    private synchronized List<String> getIgnoreNames(UUID owner) throws SQLException {
        List<String> names = new ArrayList<>();
        try (PreparedStatement query = database.prepareStatement("SELECT target_name FROM ignores WHERE owner_uuid=? ORDER BY target_name COLLATE NOCASE")) {
            query.setString(1, owner.toString());
            try (ResultSet result = query.executeQuery()) { while (result.next()) names.add(result.getString(1)); }
        }
        return names;
    }

    private String message(String key) {
        return getMessages().getString("prefix", "<white>Fun</white><aqua>Chat</aqua> <dark_gray>»</dark_gray> ")
                + getMessages().getString("messages." + key, "<red>Missing message: " + key + "</red>");
    }

    private org.bukkit.configuration.file.FileConfiguration messages;
    private org.bukkit.configuration.file.FileConfiguration getMessages() {
        if (messages == null) messages = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new File(getDataFolder(), "messages.yml"));
        return messages;
    }

    private void send(CommandSender recipient, String key, String... replacements) {
        String raw = message(key);
        for (int i = 0; i + 1 < replacements.length; i += 2) raw = raw.replace("{" + replacements[i] + "}", replacements[i + 1]);
        recipient.sendMessage(MM.deserialize(raw));
    }

    private boolean allowed(CommandSender sender, String permission) {
        if (sender.hasPermission(permission)) return true;
        send(sender, "no-permission");
        return false;
    }

    private Component playerMessage(Player sender, String raw) {
        return sender.hasPermission("funchat.color") || sender.hasPermission("funchat.format")
                ? MM.deserialize(raw) : Component.text(raw);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        String raw = PLAIN.serialize(event.message());
        if (!player.hasPermission("funchat.admin") && (chatMuted || !getConfig().getBoolean("chat.enabled", true))) {
            event.setCancelled(true); send(player, "chat-muted"); return;
        }
        if (!player.hasPermission("funchat.admin") && !player.hasPermission("funchat.use")) {
            event.setCancelled(true); return;
        }
        int max = Math.max(1, getConfig().getInt("chat.max-length", 256));
        if (raw.length() > max) { event.setCancelled(true); send(player, "too-long", "limit", String.valueOf(max)); return; }
        long now = System.currentTimeMillis();
        long cooldown = Math.max(0, getConfig().getLong("chat.cooldown-seconds", 1));
        long last = lastChat.getOrDefault(player.getUniqueId(), 0L);
        long slowSeconds = Math.max(0, getConfig().getLong("chat.slowmode-seconds", 0));
        long slow = Math.max(0, slowSeconds * 1000 - (now - lastGlobalChat.get()));
        long wait = Math.max(cooldown * 1000 - (now - last), slow);
        if (!player.hasPermission("funchat.admin") && wait > 0) {
            event.setCancelled(true); send(player, "cooldown", "seconds", String.format(Locale.ROOT, "%.1f", wait / 1000.0)); return;
        }
        lastChat.put(player.getUniqueId(), now);
        lastGlobalChat.set(now);
        int duplicateWindow = getConfig().getInt("chat.spam.duplicate-window-seconds", 5);
        if (!player.hasPermission("funchat.admin") && raw.equalsIgnoreCase(lastText.get(player.getUniqueId()))
                && now - lastTextAt.getOrDefault(player.getUniqueId(), 0L) < duplicateWindow * 1000L) {
            event.setCancelled(true); send(player, "spam"); return;
        }
        lastText.put(player.getUniqueId(), raw);
        lastTextAt.put(player.getUniqueId(), now);
        if (!player.hasPermission("funchat.admin") && getConfig().getBoolean("chat.spam.caps.enabled", true)) {
            long letters = raw.chars().filter(Character::isLetter).count();
            long upper = raw.chars().filter(Character::isUpperCase).count();
            int min = getConfig().getInt("chat.spam.caps.minimum-letters", 10);
            int percent = getConfig().getInt("chat.spam.caps.maximum-percent", 80);
            if (letters >= min && upper * 100 / Math.max(1, letters) > percent) {
                event.setCancelled(true); send(player, "caps"); return;
            }
        }
        if (!player.hasPermission("funchat.admin") && filterMessage(player, raw)) {
            event.setCancelled(true); send(player, "filtered"); return;
        }
        Component body = playerMessage(player, raw);
        String format = getConfig().getString("chat.format", "<white>{player}</white><dark_gray> » </dark_gray><white>{message}</white>");
        event.renderer((source, displayName, renderedMessage, viewer) ->
                MM.deserialize(format, Placeholder.unparsed("player", source.getName()), Placeholder.component("message", body)));
        if (getConfig().getBoolean("chat.local.enabled", false)) {
            double radius = Math.max(1, getConfig().getDouble("chat.local.radius", 100));
            event.viewers().removeIf(audience -> {
                if (!(audience instanceof Player recipient)) return false;
                return !recipient.getWorld().equals(player.getWorld())
                        || recipient.getLocation().distanceSquared(player.getLocation()) > radius * radius;
            });
        }
        Set<UUID> blockedFor = ignored.entrySet().stream().filter(entry -> entry.getValue().contains(player.getUniqueId()))
                .map(Map.Entry::getKey).collect(Collectors.toSet());
        event.viewers().removeIf(audience -> audience instanceof Player recipient && blockedFor.contains(recipient.getUniqueId()));
        for (UUID spy : socialSpy) {
            Player staff = Bukkit.getPlayer(spy);
            if (staff != null && staff.isOnline() && !staff.getUniqueId().equals(player.getUniqueId())) {
                staff.sendMessage(MM.deserialize("<dark_gray>[Spy] <white>" + player.getName() + ": </white>")
                        .append(Component.text(raw)));
            }
        }
    }

    private boolean filterMessage(Player player, String raw) {
        if (!getConfig().getBoolean("chat.filters.enabled", true)) return false;
        String lower = raw.toLowerCase(Locale.ROOT);
        if (getConfig().getBoolean("chat.filters.links", false)
                && Pattern.compile("(?i)(https?://|www\\.)\\S+").matcher(raw).find()) return true;
        if (getConfig().getBoolean("chat.filters.advertising", false)
                && Pattern.compile("(?i)\\b(join|play)\\.[a-z0-9.-]+").matcher(raw).find()) return true;
        for (String word : getConfig().getStringList("chat.filters.blocked-words")) {
            if (!word.isBlank() && Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])" + Pattern.quote(word) + "(?![\\p{L}\\p{N}])").matcher(lower).find()) {
                return getConfig().getBoolean("chat.filters.cancel-on-match", true);
            }
        }
        return false;
    }

    private boolean privateMessage(Player sender, String targetName, String text) {
        if (!getConfig().getBoolean("private-messages.enabled", true)) { send(sender, "private-disabled"); return true; }
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null || !target.isOnline()) { send(sender, "player-not-found"); return true; }
        if (target.equals(sender) && !getConfig().getBoolean("private-messages.allow-self-message", false)) {
            send(sender, "player-not-found"); return true;
        }
        if (getConfig().getBoolean("ignore.prevent-private-messages", true)
                && ignored.getOrDefault(target.getUniqueId(), Collections.emptySet()).contains(sender.getUniqueId())) {
            send(sender, "target-ignores-you"); return true;
        }
        if (ignored.getOrDefault(sender.getUniqueId(), Collections.emptySet()).contains(target.getUniqueId())) {
            send(sender, "ignored-by-target"); return true;
        }
        Component body = playerMessage(sender, text);
        sender.sendMessage(MM.deserialize(message("message-sent"), Placeholder.unparsed("target", target.getName()), Placeholder.component("message", body)));
        target.sendMessage(MM.deserialize(message("message-received"), Placeholder.unparsed("sender", sender.getName()), Placeholder.component("message", body)));
        lastReply.put(sender.getUniqueId(), target.getUniqueId());
        lastReply.put(target.getUniqueId(), sender.getUniqueId());
        if (getConfig().getBoolean("private-messages.socialspy", true)) {
            for (UUID id : socialSpy) {
                Player spy = Bukkit.getPlayer(id);
                if (spy != null && !spy.equals(sender) && !spy.equals(target)) {
                    spy.sendMessage(MM.deserialize("<dark_gray>[SocialSpy] <white>" + sender.getName() + " → " + target.getName() + ": </white>").append(body));
                }
            }
        }
        return true;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("chat")) {
            if (args.length == 0) { send(sender, "usage-chat"); return true; }
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "clear" -> {
                    if (!allowed(sender, "funchat.admin.clear")) return true;
                    for (Player online : Bukkit.getOnlinePlayers()) {
                        for (int i = 0; i < 100; i++) online.sendMessage(Component.empty());
                        send(online, "chat-cleared-notice");
                    }
                    send(sender, "chat-cleared");
                }
                case "mute" -> { if (!allowed(sender, "funchat.admin.mute")) return true; chatMuted = true; send(sender, "chat-muted-by-admin"); }
                case "unmute" -> { if (!allowed(sender, "funchat.admin.mute")) return true; chatMuted = false; send(sender, "chat-unmuted"); }
                case "slowmode" -> {
                    if (!allowed(sender, "funchat.admin.mute")) return true;
                    if (args.length < 2) { send(sender, "usage-chat"); return true; }
                    try {
                        int seconds = Math.max(0, Math.min(3600, Integer.parseInt(args[1])));
                        getConfig().set("chat.slowmode-seconds", seconds);
                        saveConfig();
                        send(sender, "slowmode-set", "seconds", String.valueOf(seconds));
                    } catch (NumberFormatException exception) { send(sender, "usage-chat"); }
                }
                case "reload" -> {
                    if (!allowed(sender, "funchat.admin.reload")) return true;
                    reloadConfig(); messages = null; send(sender, "reloaded");
                }
                default -> send(sender, "usage-chat");
            }
            return true;
        }
        if (!(sender instanceof Player player)) { send(sender, "player-only"); return true; }
        switch (name) {
            case "msg" -> {
                if (!allowed(sender, "funchat.private")) return true;
                if (args.length < 2) { send(sender, "usage", "usage", "/" + label + " <player> <message>"); return true; }
                privateMessage(player, args[0], String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)));
            }
            case "reply" -> {
                if (!allowed(sender, "funchat.private")) return true;
                if (args.length == 0) { send(sender, "usage", "usage", "/" + label + " <message>"); return true; }
                UUID target = lastReply.get(player.getUniqueId());
                Player recipient = target == null ? null : Bukkit.getPlayer(target);
                if (recipient == null) send(sender, "reply-empty");
                else privateMessage(player, recipient.getName(), String.join(" ", args));
            }
            case "ignore", "unignore" -> {
                if (!allowed(sender, "funchat.ignore")) return true;
                if (args.length != 1) { send(sender, "usage", "usage", "/" + label + " <player>"); return true; }
                Player target = Bukkit.getPlayerExact(args[0]);
                if (target == null) { send(sender, "player-not-found"); return true; }
                if (target.equals(player)) { send(sender, "ignore-self"); return true; }
                try {
                    if (name.equals("ignore")) {
                        if (ignored.getOrDefault(player.getUniqueId(), Collections.emptySet()).contains(target.getUniqueId())) send(sender, "ignore-exists");
                        else { addIgnore(player.getUniqueId(), target.getUniqueId(), target.getName()); send(sender, "ignore-added", "player", target.getName()); }
                    } else {
                        if (!ignored.getOrDefault(player.getUniqueId(), Collections.emptySet()).contains(target.getUniqueId())) send(sender, "ignore-missing");
                        else { removeIgnore(player.getUniqueId(), target.getUniqueId()); send(sender, "ignore-removed", "player", target.getName()); }
                    }
                } catch (SQLException exception) { getLogger().warning("Ignore update failed: " + exception.getMessage()); send(sender, "filtered"); }
            }
            case "ignorelist" -> {
                if (!allowed(sender, "funchat.ignore")) return true;
                try {
                    List<String> names = getIgnoreNames(player.getUniqueId());
                    if (names.isEmpty()) send(sender, "ignore-list-empty");
                    else send(sender, "ignore-list", "players", String.join(", ", names));
                } catch (SQLException exception) { getLogger().warning("Ignore list failed: " + exception.getMessage()); }
            }
            case "socialspy" -> {
                if (!allowed(sender, "funchat.socialspy")) return true;
                if (socialSpy.remove(player.getUniqueId())) send(sender, "socialspy-off");
                else { socialSpy.add(player.getUniqueId()); send(sender, "socialspy-on"); }
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (command.getName().equalsIgnoreCase("chat") && args.length == 1) return List.of("clear", "mute", "unmute", "slowmode", "reload").stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        if (command.getName().equalsIgnoreCase("msg") || command.getName().equalsIgnoreCase("ignore") || command.getName().equalsIgnoreCase("unignore")) {
            if (args.length == 1) return Bukkit.getOnlinePlayers().stream().map(Player::getName).filter(s -> s.toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        return List.of();
    }
}