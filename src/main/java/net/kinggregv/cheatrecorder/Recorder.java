package net.kinggregv.cheatrecorder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.senseiwells.replay.ServerReplay;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.UUID;

/** Everything that touches ServerReplay, the mod that does the recording. */
final class Recorder {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	/** One folder per player name; "recordings" is next to the server's config folder. */
	static final Path FOLDER = FabricLoader.getInstance().getGameDir().resolve("recordings").resolve("players");

	// ServerReplay's recorder library is packed inside its jar, where the compiler can't see it
	private static Method recordersOf;
	private static Method addMarker;

	private Recorder() {
	}

	/** Makes ServerReplay record everyone from the moment they join. Settings of it not named here stay as they are. */
	static void setUp() {
		Config config = Config.get();
		Path file = FabricLoader.getInstance().getConfigDir().resolve("server-replay").resolve("config.json");
		JsonObject settings = new JsonObject();
		try {
			if (Files.exists(file)) settings = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
		} catch (IOException | RuntimeException e) {
			CheatRecorder.LOG.warn("Couldn't read {}, starting it over", file, e);
		}
		settings.addProperty("default_encoding", "flashback");
		settings.addProperty("player_recording_path", FOLDER.toString());
		settings.addProperty("player_recording_name", "{username}");
		settings.addProperty("max_duration", config.minutesPerRecording + "m");
		settings.addProperty("restart_after_max_duration", true);
		settings.addProperty("record_hotbar", true);
		settings.addProperty("recover_unsaved_replays", false); // Rescue does
		settings.addProperty("notify_admins_of_status", config.tellOperators);
		settings.addProperty("automatically_record", true);
		settings.add("player_predicate", predicate(config));
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, GSON.toJson(settings));
			ServerReplay.INSTANCE.reload();
			findMethods();
		} catch (IOException | ReflectiveOperationException e) {
			throw new IllegalStateException("Cheat Recorder couldn't set up the recording", e);
		}
	}

	private static JsonObject predicate(Config config) {
		JsonObject predicate = new JsonObject();
		if (config.recordOperators) {
			predicate.addProperty("type", "all");
			return predicate;
		}
		JsonObject operator = new JsonObject();
		operator.addProperty("type", "has_op");
		predicate.addProperty("type", "not");
		predicate.add("predicate", operator);
		return predicate;
	}

	private static void findMethods() throws ReflectiveOperationException {
		recordersOf = Class.forName("net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders").getMethod("get", UUID.class);
		// Kotlin's version of addMarker(name, position, rotation, time, color) in which arguments can be left out
		addMarker = Arrays.stream(Class.forName("net.casual.arcade.replay.recorder.ReplayRecorder").getMethods())
				.filter(m -> m.getName().startsWith("addMarker-") && m.getName().endsWith("$default") && m.getParameterCount() == 8)
				.findFirst().orElseThrow(() -> new NoSuchMethodException("ReplayRecorder.addMarker"));
	}

	private static Collection<?> recordersOf(ServerPlayer player) {
		try {
			return (Collection<?>) recordersOf.invoke(null, player.getUUID());
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

	static boolean isRecording(ServerPlayer player) {
		return !recordersOf(player).isEmpty();
	}

	/** Puts a mark on the timeline of the recording of this player. */
	static void mark(ServerPlayer player, String text, int color) {
		try {
			for (Object recorder : recordersOf(player)) {
				// the bits say which arguments are left out: position, rotation and time, so here and now
				addMarker.invoke(null, recorder, text, null, null, 0L, color, 0b01110, null);
			}
		} catch (ReflectiveOperationException e) {
			CheatRecorder.LOG.warn("Couldn't mark \"{}\" in the recording of {}", text, player.getScoreboardName(), e);
		}
	}
}
