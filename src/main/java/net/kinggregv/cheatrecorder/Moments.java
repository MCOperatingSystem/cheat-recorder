package net.kinggregv.cheatrecorder;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Notices the moments worth looking at and marks them in the recording and in the player's moments.txt. */
public final class Moments {
	/** Things only a cheat or a bad connection does. */
	private static final int SUSPICIOUS = 0xFF3030;
	private static final int FIGHT = 0xFFA030;
	private static final int ORE = 0x40D0FF;

	/** A moment isn't marked again for the same player and thing within this many ticks. */
	private static final int REPEAT = 20 * 30;
	/** An ore this close to the last one belongs to the same vein. */
	private static final int VEIN = 6;
	/** Where players were in the last second: what someone with a slow connection still sees. */
	private static final int REMEMBERED_TICKS = 20;
	/** The game kicks for flying after 80 ticks in the air. */
	private static final int FLOATING_TICKS = 30;
	private static final int SETTLING_TICKS = 40;
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private static final Map<UUID, Watched> PLAYERS = new HashMap<>();

	private Moments() {
	}

	private static final class Watched {
		final Map<String, Integer> lastMarked = new HashMap<>();
		final Deque<AABB> boxes = new ArrayDeque<>();
		/** What happened in the current tick, and in which color to mark it. */
		final List<String> now = new ArrayList<>();
		int color;
		BlockPos lastOre;
		Block lastOreKind;
	}

	static void register() {
		ServerTickEvents.END_SERVER_TICK.register(Moments::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((connection, server) ->
				server.execute(() -> {
					if (server.getPlayerList().getPlayer(connection.player.getUUID()) == null) PLAYERS.remove(connection.player.getUUID());
				}));

		PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
			if (player instanceof ServerPlayer miner && !miner.isCreative()) mined(miner, pos, state);
		});

		AttackEntityCallback.EVENT.register((player, level, hand, target, hit) -> {
			if (player instanceof ServerPlayer attacker && target instanceof ServerPlayer victim && !attacker.isSpectator()) {
				attacked(attacker, victim);
			}
			return InteractionResult.PASS;
		});

		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (!(entity instanceof ServerPlayer victim)) return;
			if (source.getEntity() instanceof ServerPlayer killer && killer != victim) {
				mark(killer, "Killed " + victim.getScoreboardName(), FIGHT);
				mark(victim, "Killed by " + killer.getScoreboardName(), FIGHT);
			} else {
				mark(victim, "Died", FIGHT);
			}
		});
	}

	private static Watched watched(ServerPlayer player) {
		return PLAYERS.computeIfAbsent(player.getUUID(), id -> new Watched());
	}

	private static void tick(MinecraftServer server) {
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			Watched watched = watched(player);
			watched.boxes.addLast(player.getBoundingBox());
			if (watched.boxes.size() > REMEMBERED_TICKS) watched.boxes.removeFirst();
			if (!watched.now.isEmpty()) {
				Recorder.mark(player, String.join(", ", watched.now), watched.color);
				watched.now.clear();
			}
		}
	}

	private static void mined(ServerPlayer player, BlockPos pos, BlockState state) {
		Block kind = state.is(Blocks.DEEPSLATE_DIAMOND_ORE) ? Blocks.DIAMOND_ORE : state.getBlock();
		if (kind != Blocks.DIAMOND_ORE && kind != Blocks.ANCIENT_DEBRIS) return;
		Watched watched = watched(player);
		boolean sameVein = kind == watched.lastOreKind && pos.distManhattan(watched.lastOre) <= VEIN;
		watched.lastOre = pos.immutable();
		watched.lastOreKind = kind;
		if (!sameVein) {
			mark(player, "Mined " + BuiltInRegistries.BLOCK.getKey(kind).getPath().replace('_', ' '), ORE);
		}
	}

	private static void attacked(ServerPlayer attacker, ServerPlayer victim) {
		markOnce(attacker, "Attacked " + victim.getScoreboardName(), FIGHT);
		// Weapons with a reach of their own, like spears
		if (attacker.getMainHandItem().has(DataComponents.ATTACK_RANGE)) return;
		Vec3 eyes = attacker.getEyePosition();
		double distance = victim.getBoundingBox().distanceToSqr(eyes);
		for (AABB box : watched(victim).boxes) distance = Math.min(distance, box.distanceToSqr(eyes));
		distance = Math.sqrt(distance);
		if (distance > attacker.entityInteractionRange() + Config.get().reachLeeway) {
			String what = "Hit " + victim.getScoreboardName() + " from too far away";
			if (isNew(attacker, what)) mark(attacker, String.format(Locale.ROOT, "%s (%.1f blocks)", what, distance), SUSPICIOUS);
		}
	}

	/** Called for every tick the game thinks a player hangs in the air without a reason. */
	public static void floating(ServerPlayer player, int ticks) {
		if (ticks == FLOATING_TICKS) markOnce(player, "Floating in the air", SUSPICIOUS);
	}

	public static void movedTooFast(ServerPlayer player) {
		// since 26.3 the game sometimes says this about the first move after joining
		if (player.tickCount >= SETTLING_TICKS) markOnce(player, "Moved too fast", SUSPICIOUS);
	}

	public static void movedThroughBlocks(ServerPlayer player) {
		markOnce(player, "Moved through blocks", SUSPICIOUS);
	}

	private static boolean isNew(ServerPlayer player, String what) {
		int now = player.level().getServer().getTickCount();
		Integer last = watched(player).lastMarked.put(what, now);
		return last == null || now - last > REPEAT;
	}

	private static void markOnce(ServerPlayer player, String what, int color) {
		if (isNew(player, what)) mark(player, what, color);
	}

	private static void mark(ServerPlayer player, String what, int color) {
		if (!Recorder.isRecording(player)) return;
		// A Flashback file has room for one mark per tick, so they are put there together at its end
		Watched watched = watched(player);
		if (watched.now.isEmpty() || color == SUSPICIOUS) watched.color = color;
		watched.now.add(what);
		BlockPos pos = player.blockPosition();
		String line = "%s  %s  (at %d %d %d)%n".formatted(LocalDateTime.now().format(TIME), what, pos.getX(), pos.getY(), pos.getZ());
		Path file = Recorder.FOLDER.resolve(player.getScoreboardName()).resolve("moments.txt");
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			CheatRecorder.LOG.warn("Couldn't write to {}", file, e);
		}
	}
}
