package com.eaglercraftranked.erv;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiolistener.PlayerAudioListener;
import de.maxhenkel.voicechat.api.audiosender.AudioSender;
import de.maxhenkel.voicechat.api.packets.EntitySoundPacket;
import de.maxhenkel.voicechat.api.packets.LocationalSoundPacket;
import de.maxhenkel.voicechat.api.packets.SoundPacket;

final class Session {

	private static final int MAX_OPUS = 1024;
	private static final int FRAMES_PER_SECOND = 60, FRAME_BURST = 60;
	private static final long END_OF_SPEECH_MS = 300;
	private static final long PEER_IDLE_MS = 60_000;
	private static final long MOVE_MS = 100;

	final Player player;
	private final Erv erv;
	private AudioSender sender;
	private PlayerAudioListener listener;
	private volatile boolean closed;
	private boolean mayListen = true;
	private long permissionAt;

	private int lastSeq = -1;
	private long sequence, frameAt, bucketAt = System.nanoTime();
	private double bucket = FRAME_BURST;
	private boolean talking;
	private volatile long sent, received;

	private final Map<UUID, Peer> peers = new HashMap<>();
	private int nextIndex;
	private String groups = "";

	private static final class Peer {
		int index;
		long heardAt, movedAt;
		String place = "";
	}

	private Session(Erv erv, Player player) {
		this.erv = erv;
		this.player = player;
	}

	static Session open(Erv erv, VoicechatServerApi api, Player player) {
		VoicechatConnection c = api.getConnectionOf(player.getUniqueId());
		if (c == null || c.isInstalled()) {
			return null;
		}
		Session s = new Session(erv, player);
		s.sender = api.createAudioSender(c);
		if (!api.registerAudioSender(s.sender)) {
			erv.getLogger().warning(player.getName() + " can only listen: another plugin sends their voice.");
			s.sender = null;
		}
		s.listener = api.playerAudioListenerBuilder().setPlayer(player.getUniqueId()).setPacketListener(s::heard).build();
		erv.text(player, "{\"t\":\"hello\",\"you\":\"" + escape(player.getName()) + "\",\"range\":" + num(api.getVoiceChatDistance())
				+ ",\"peers\":[],\"hb\":1}");
		api.registerAudioListener(s.listener);
		c.setConnected(true);
		return s;
	}

	void close(VoicechatServerApi api) {
		closed = true;
		if (api == null) {
			return;
		}
		if (sender != null) {
			api.unregisterAudioSender(sender);
		}
		api.unregisterAudioListener(listener);
		VoicechatConnection c = api.getConnectionOf(player.getUniqueId());
		if (c != null) {
			c.setConnected(false);
		}
	}

	void groups(String json) {
		if (!json.equals(groups)) {
			groups = json;
			erv.text(player, json);
		}
	}

	// [1][seq u16][opus]
	void voice(byte[] m) {
		int len = m.length - 3;
		if (closed || sender == null || len < 1 || len > MAX_OPUS || !allowed()) {
			return;
		}
		int seq = (m[1] & 0xFF) << 8 | m[2] & 0xFF;
		int d = lastSeq < 0 ? 1 : (short) (seq - lastSeq);
		if (talking && d <= 0 && d > -50) {
			return;
		}
		sequence += talking && d > 0 && d <= 10 ? d : 1;
		lastSeq = seq;
		frameAt = System.nanoTime();
		talking = true;
		if (sender.canSend() && sender.sequenceNumber(sequence).send(Arrays.copyOfRange(m, 3, m.length))) {
			++sent;
		}
	}

	private boolean allowed() {
		long now = System.nanoTime();
		bucket = Math.min(FRAME_BURST, bucket + (now - bucketAt) / 1e9 * FRAMES_PER_SECOND);
		bucketAt = now;
		if (bucket < 1) {
			return false;
		}
		--bucket;
		return true;
	}

	private void heard(SoundPacket p) {
		byte[] opus = p.getOpusEncodedData();
		if (!closed && opus != null && opus.length > 0 && opus.length <= MAX_OPUS) {
			erv.run(() -> play(p, opus));
		}
	}

	private void play(SoundPacket p, byte[] opus) {
		if (closed || !mayListen) {
			return;
		}
		long now = System.nanoTime();
		Peer peer = peers.get(p.getChannelId());
		if (peer == null) {
			if (place(p) == null) {
				return;
			}
			peer = new Peer();
			peer.index = nextIndex++ & 0xFFFF;
			peers.put(p.getChannelId(), peer);
			erv.text(player, "{\"t\":\"join\",\"i\":" + peer.index + ",\"n\":\"" + escape(name(p.getChannelId())) + "\"}");
		}
		peer.heardAt = now;
		if (peer.place.isEmpty() || now - peer.movedAt >= MOVE_MS * 1_000_000L) {
			String place = place(p);
			if (place != null && !place.equals(peer.place)) {
				peer.place = place;
				peer.movedAt = now;
				erv.text(player, "{\"t\":\"at\",\"i\":" + peer.index + place + "}");
			}
		}
		int seq = (int) p.getSequenceNumber();
		byte[] out = new byte[5 + opus.length];
		out[0] = 1;
		out[1] = (byte) (peer.index >> 8);
		out[2] = (byte) peer.index;
		out[3] = (byte) (seq >> 8);
		out[4] = (byte) seq;
		System.arraycopy(opus, 0, out, 5, opus.length);
		erv.send(player, out);
		++received;
	}

	private static String name(UUID channel) {
		Player p = Bukkit.getPlayer(channel);
		return p != null ? p.getName() : "#" + channel.toString().substring(0, 13);
	}

	private String place(SoundPacket p) {
		double x, y, z;
		float distance;
		if (p instanceof EntitySoundPacket e) {
			Player speaker = Bukkit.getPlayer(e.getEntityUuid());
			Location l = speaker != null ? speaker.getEyeLocation() : erv.where(e.getEntityUuid());
			if (l == null) {
				return null;
			}
			x = l.getX();
			y = l.getY();
			z = l.getZ();
			distance = e.getDistance();
		} else if (p instanceof LocationalSoundPacket l) {
			x = l.getPosition().getX();
			y = l.getPosition().getY();
			z = l.getPosition().getZ();
			distance = l.getDistance();
		} else {
			return ",\"c\":1";
		}
		return ",\"x\":" + num(x) + ",\"y\":" + num(y) + ",\"z\":" + num(z) + ",\"d\":" + num(distance);
	}

	void tick() {
		long now = System.nanoTime();
		if (talking && now - frameAt > END_OF_SPEECH_MS * 1_000_000L) {
			talking = false;
			sequence = 0;
			lastSeq = -1;
			if (sender != null && !closed) {
				sender.reset();
			}
		}
		if (now - permissionAt > 1_000_000_000L) {
			permissionAt = now;
			mayListen = player.hasPermission("voicechat.listen");
			for (Iterator<Peer> it = peers.values().iterator(); it.hasNext();) {
				Peer p = it.next();
				if (now - p.heardAt > PEER_IDLE_MS * 1_000_000L) {
					it.remove();
					erv.text(player, "{\"t\":\"leave\",\"i\":" + p.index + "}");
				}
			}
		}
	}

	String status() {
		return player.getName() + ": " + sent + " voice packets sent, " + received + " heard" + (sender == null ? ", listen only" : "");
	}

	private static String num(double v) {
		return String.format(Locale.ROOT, "%.2f", v);
	}

	private static String escape(String s) {
		return s.replace("\\", "\\\\").replace("\"", "\\\"");
	}
}
