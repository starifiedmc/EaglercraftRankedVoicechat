package com.eaglercraftranked.erv;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;

final class Groups {

	private static final Pattern NAME = Pattern.compile("^[^\\p{C}\\s][^\\p{C}]{0,23}$");
	private static final int MAX_GROUPS = 60, MAX_MEMBERS = 12;
	private static final int MAX_WRONG = 10;
	private static final long WRONG_NS = 60_000_000_000L;

	private final Erv erv;
	private final Map<UUID, String> passwords = new HashMap<>();
	private final Map<UUID, Wrong> wrong = new HashMap<>();
	private boolean warned;

	private static final class Wrong {
		int count;
		long since;
	}

	Groups(Erv erv) {
		this.erv = erv;
	}

	private static boolean allowed(VoicechatServerApi api, Player p) {
		return api.getServerConfig().getBoolean("enable_groups", true) && p.hasPermission("voicechat.groups");
	}

	void update(VoicechatServerApi api, Iterable<Session> sessions) {
		Map<UUID, List<String>> members = new HashMap<>();
		Map<UUID, UUID> own = new HashMap<>();
		for (Player p : Bukkit.getOnlinePlayers()) {
			VoicechatConnection c = api.getConnectionOf(p.getUniqueId());
			Group g = c == null ? null : c.getGroup();
			if (g != null) {
				members.computeIfAbsent(g.getId(), u -> new ArrayList<>()).add(p.getName());
				own.put(p.getUniqueId(), g.getId());
			}
		}
		List<Group> groups = new ArrayList<>(api.getGroups());
		groups.sort(Comparator.comparing(Group::getName, String.CASE_INSENSITIVE_ORDER).thenComparing(Group::getId));
		passwords.keySet().removeIf(id -> groups.stream().noneMatch(g -> g.getId().equals(id)));
		for (Session s : sessions) {
			s.groups(json(groups, members, own.get(s.player.getUniqueId()), allowed(api, s.player)));
		}
	}

	private static String json(List<Group> groups, Map<UUID, List<String>> members, UUID own, boolean allowed) {
		JsonObject o = new JsonObject();
		o.addProperty("t", "groups");
		o.addProperty("on", allowed);
		JsonArray list = new JsonArray();
		for (Group g : groups) {
			boolean mine = g.getId().equals(own);
			if (!mine && (!allowed || g.isHidden() || list.size() >= MAX_GROUPS)) {
				continue;
			}
			JsonObject e = new JsonObject();
			e.addProperty("id", g.getId().toString());
			e.addProperty("n", g.getName());
			e.addProperty("y", g.getType() == Group.Type.OPEN ? "open" : g.getType() == Group.Type.ISOLATED ? "isolated" : "normal");
			if (g.hasPassword()) {
				e.addProperty("p", 1);
			}
			if (mine) {
				e.addProperty("in", 1);
			}
			List<String> names = members.getOrDefault(g.getId(), List.of());
			JsonArray m = new JsonArray();
			names.stream().limit(MAX_MEMBERS).forEach(m::add);
			e.add("m", m);
			e.addProperty("c", names.size());
			list.add(e);
		}
		o.add("list", list);
		return o.toString();
	}

	String create(VoicechatServerApi api, Player p, String name, String password, String type) {
		VoicechatConnection c = api.getConnectionOf(p.getUniqueId());
		if (c == null || !allowed(api, p)) {
			return "denied";
		}
		String pass = password.isEmpty() ? null : password;
		if (!NAME.matcher(name).matches()) {
			return "name";
		}
		if (pass != null && !NAME.matcher(pass).matches()) {
			return "password";
		}
		Group g = api.groupBuilder().setName(name).setPassword(pass)
				.setType("open".equals(type) ? Group.Type.OPEN : "isolated".equals(type) ? Group.Type.ISOLATED : Group.Type.NORMAL).build();
		if (c.isInGroup()) {
			c.setGroup(null);
		}
		c.setGroup(g);
		if (!in(api, p, g.getId())) {
			return "denied";
		}
		if (pass != null) {
			passwords.put(g.getId(), pass);
		}
		return null;
	}

	String join(VoicechatServerApi api, Player p, String id, String password) {
		VoicechatConnection c = api.getConnectionOf(p.getUniqueId());
		if (c == null || !allowed(api, p)) {
			return "denied";
		}
		Group g;
		try {
			g = api.getGroup(UUID.fromString(id));
		} catch (IllegalArgumentException e) {
			g = null;
		}
		if (g == null || g.isHidden()) {
			return "gone";
		}
		if (in(api, p, g.getId())) {
			return null;
		}
		if (g.hasPassword()) {
			Wrong w = wrong.computeIfAbsent(p.getUniqueId(), u -> new Wrong());
			long now = System.nanoTime();
			if (w.count == 0 || now - w.since > WRONG_NS) {
				w.count = 0;
				w.since = now;
			}
			if (w.count >= MAX_WRONG) {
				return "wait";
			}
			String right = password(g);
			if (right == null) {
				return "denied";
			}
			if (!right.equals(password)) {
				++w.count;
				return "wrong";
			}
			w.count = 0;
		}
		// empty groups are only removed when someone leaves
		if (c.isInGroup()) {
			c.setGroup(null);
		}
		c.setGroup(g);
		return in(api, p, g.getId()) ? null : "denied";
	}

	void leave(VoicechatServerApi api, Player p) {
		VoicechatConnection c = api.getConnectionOf(p.getUniqueId());
		if (c != null && c.isInGroup()) {
			c.setGroup(null);
		}
	}

	void quit(UUID player) {
		wrong.remove(player);
	}

	private static boolean in(VoicechatServerApi api, Player p, UUID group) {
		VoicechatConnection c = api.getConnectionOf(p.getUniqueId());
		return c != null && c.getGroup() != null && c.getGroup().getId().equals(group);
	}

	// the API has no getter for the password
	private String password(Group g) {
		String known = passwords.get(g.getId());
		if (known != null) {
			return known;
		}
		try {
			Method m = g.getClass().getMethod("getGroup");
			Object inner = m.invoke(g);
			return (String) inner.getClass().getMethod("getPassword").invoke(inner);
		} catch (ReflectiveOperationException | RuntimeException e) {
			if (!warned) {
				warned = true;
				erv.getLogger().warning("This Simple Voice Chat version doesn't show group passwords: Eaglercraft Ranked players can't join groups with a password. " + e);
			}
			return null;
		}
	}
}
