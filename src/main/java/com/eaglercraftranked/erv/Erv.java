package com.eaglercraftranked.erv;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.CreateGroupEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.JoinGroupEvent;
import de.maxhenkel.voicechat.api.events.LeaveGroupEvent;
import de.maxhenkel.voicechat.api.events.RemoveGroupEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;

public final class Erv extends JavaPlugin implements Listener, PluginMessageListener, VoicechatPlugin {

	static final String CHANNEL = "erv:voice";
	static final int VERSION = 1;
	private static final int MAX_MESSAGE = 2048;

	private final Map<UUID, String> clients = new ConcurrentHashMap<>();
	private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
	private ScheduledExecutorService thread;
	private volatile VoicechatServerApi api;
	// Bukkit.getEntity only works on the main thread
	private final Map<UUID, Tracked> tracked = new ConcurrentHashMap<>();

	private final Groups groups = new Groups(this);
	private volatile boolean groupsChanged;
	private int groupsAt;

	private static final class Tracked {
		volatile Location at;
		volatile long wantedAt;
	}

	@Override
	public void onEnable() {
		BukkitVoicechatService service = getServer().getServicesManager().load(BukkitVoicechatService.class);
		if (service == null) {
			getLogger().severe("Simple Voice Chat is not running, ERV has nothing to connect to.");
			getServer().getPluginManager().disablePlugin(this);
			return;
		}
		thread = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread t = new Thread(r, "ERV");
			t.setDaemon(true);
			return t;
		});
		thread.scheduleWithFixedDelay(this::tick, 100, 100, TimeUnit.MILLISECONDS);
		getServer().getScheduler().runTaskTimer(this, () -> {
			track();
			groups();
		}, 2, 2);
		getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
		getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
		getServer().getPluginManager().registerEvents(this, this);
		service.registerPlugin(this);
	}

	@Override
	public void onDisable() {
		VoicechatServerApi a = api;
		api = null;
		for (UUID id : sessions.keySet()) {
			leave(id, a);
		}
		clients.clear();
		if (thread != null) {
			thread.shutdownNow();
		}
	}

	@Override
	public String getPluginId() {
		return "erv";
	}

	@Override
	public void registerEvents(EventRegistration events) {
		events.registerEvent(VoicechatServerStartedEvent.class, e -> {
			api = e.getVoicechat();
			getLogger().info("Connected to Simple Voice Chat, range " + Math.round(api.getVoiceChatDistance()) + " blocks.");
			for (UUID id : clients.keySet()) {
				Player p = Bukkit.getPlayer(id);
				if (p != null) {
					announce(p);
				}
			}
		});
		// fired before the change is applied
		events.registerEvent(CreateGroupEvent.class, e -> groupsChanged = true);
		events.registerEvent(JoinGroupEvent.class, e -> groupsChanged = true);
		events.registerEvent(LeaveGroupEvent.class, e -> groupsChanged = true);
		events.registerEvent(RemoveGroupEvent.class, e -> groupsChanged = true);
		events.registerEvent(VoicechatServerStoppedEvent.class, e -> {
			api = null;
			for (UUID id : sessions.keySet()) {
				leave(id, null);
			}
			for (UUID id : clients.keySet()) {
				Player p = Bukkit.getPlayer(id);
				if (p != null) {
					text(p, "{\"t\":\"off\"}");
				}
			}
		});
	}

	@Override
	public void onPluginMessageReceived(String channel, Player player, byte[] message) {
		if (!CHANNEL.equals(channel) || message.length < 2 || message.length > MAX_MESSAGE) {
			return;
		}
		if (message[0] == 1) {
			Session s = sessions.get(player.getUniqueId());
			if (s != null) {
				run(() -> s.voice(message));
			}
			return;
		}
		if (message[0] != 0) {
			return;
		}
		JsonObject o;
		try {
			JsonElement e = JsonParser.parseString(new String(message, 1, message.length - 1, StandardCharsets.UTF_8));
			if (!e.isJsonObject()) {
				return;
			}
			o = e.getAsJsonObject();
		} catch (JsonParseException e) {
			return;
		}
		switch (string(o, "t")) {
			case "who" -> {
				clients.computeIfAbsent(player.getUniqueId(), u -> Long.toHexString(UUID.randomUUID().getMostSignificantBits()));
				announce(player);
			}
			case "join" -> join(player);
			case "leave" -> leave(player.getUniqueId(), api);
			case "ping" -> text(player, "{\"t\":\"pong\"}");
			case "group-new", "group-join", "group-leave" -> group(player, o);
			default -> {
			}
		}
	}

	private static String string(JsonObject o, String key) {
		JsonElement e = o.get(key);
		return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
	}

	private void group(Player p, JsonObject o) {
		VoicechatServerApi a = api;
		Session s = sessions.get(p.getUniqueId());
		if (a == null || s == null) {
			return;
		}
		String problem = null;
		switch (string(o, "t")) {
			case "group-new" -> problem = groups.create(a, p, string(o, "n"), string(o, "p"), string(o, "y"));
			case "group-join" -> problem = groups.join(a, p, string(o, "id"), string(o, "p"));
			default -> groups.leave(a, p);
		}
		groups.update(a, sessions.values());
		text(p, problem == null ? "{\"t\":\"group\"}" : "{\"t\":\"group\",\"e\":\"" + problem + "\"}");
	}

	private void groups() {
		VoicechatServerApi a = api;
		if (a == null || sessions.isEmpty() || !groupsChanged && ++groupsAt < 10) {
			return;
		}
		groupsChanged = false;
		groupsAt = 0;
		groups.update(a, sessions.values());
	}

	private void announce(Player p) {
		String id = clients.get(p.getUniqueId());
		if (api != null && id != null) {
			text(p, "{\"t\":\"erv\",\"v\":" + VERSION + ",\"id\":\"" + id + "\"}");
		}
	}

	private void join(Player p) {
		VoicechatServerApi a = api;
		if (a == null || !clients.containsKey(p.getUniqueId())) {
			return;
		}
		leave(p.getUniqueId(), a);
		Session s = Session.open(this, a, p);
		if (s != null) {
			sessions.put(p.getUniqueId(), s);
			groupsChanged = true;
		}
	}

	private void leave(UUID id, VoicechatServerApi a) {
		Session s = sessions.remove(id);
		if (s != null) {
			s.close(a);
		}
	}

	@EventHandler
	public void onQuit(PlayerQuitEvent e) {
		leave(e.getPlayer().getUniqueId(), api);
		clients.remove(e.getPlayer().getUniqueId());
		groups.quit(e.getPlayer().getUniqueId());
	}

	private void tick() {
		for (Session s : sessions.values()) {
			try {
				s.tick();
			} catch (RuntimeException e) {
				getLogger().log(Level.WARNING, "Voice tick failed for " + s.player.getName(), e);
			}
		}
	}

	Location where(UUID entity) {
		Tracked t = tracked.computeIfAbsent(entity, u -> new Tracked());
		t.wantedAt = System.nanoTime();
		return t.at;
	}

	private void track() {
		if (tracked.isEmpty()) {
			return;
		}
		long now = System.nanoTime();
		tracked.values().removeIf(t -> now - t.wantedAt > 2_000_000_000L);
		tracked.forEach((id, t) -> {
			Entity e = Bukkit.getEntity(id);
			t.at = e == null ? null : e instanceof LivingEntity l ? l.getEyeLocation() : e.getLocation();
		});
	}

	void run(Runnable r) {
		try {
			thread.execute(() -> {
				try {
					r.run();
				} catch (RuntimeException e) {
					getLogger().log(Level.WARNING, "Voice packet failed", e);
				}
			});
		} catch (RejectedExecutionException e) {
			// shutting down
		}
	}

	void text(Player p, String json) {
		byte[] b = json.getBytes(StandardCharsets.UTF_8), out = new byte[b.length + 1];
		System.arraycopy(b, 0, out, 1, b.length);
		send(p, out);
	}

	void send(Player p, byte[] message) {
		if (isEnabled() && p.isOnline()) {
			p.sendPluginMessage(this, CHANNEL, message);
		}
	}

	@Override
	public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
		VoicechatServerApi a = api;
		sender.sendMessage("ERV " + getPluginMeta().getVersion() + ": " + (a == null ? "waiting for Simple Voice Chat"
				: "connected to Simple Voice Chat, range " + Math.round(a.getVoiceChatDistance()) + " blocks"));
		sender.sendMessage(clients.size() + " Eaglercraft Ranked players online, " + sessions.size() + " in voice chat.");
		for (Session s : sessions.values()) {
			sender.sendMessage(" " + s.status());
		}
		return true;
	}
}
