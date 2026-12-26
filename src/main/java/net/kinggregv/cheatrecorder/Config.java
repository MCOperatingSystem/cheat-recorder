package net.kinggregv.cheatrecorder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

/** config/cheat-recorder.json, read when the server starts. */
public final class Config {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("cheat-recorder.json");

	/** A new file is started for a player after this long. */
	public int minutesPerRecording = 60;
	/** Recordings older than this are deleted. 0 = never. */
	public int keepDays = 7;
	/** The oldest recordings are deleted once all of them together are bigger than this. 0 = no limit. */
	public double maxGigabytes = 20;
	/** Whether the server's operators are recorded too. */
	public boolean recordOperators = true;
	/** Whether operators get a chat message whenever a recording starts or is saved. */
	public boolean tellOperators = false;
	/** A hit on a player is marked when it came from this many blocks further than the game allows. */
	public double reachLeeway = 0.5;

	private static Config instance = new Config();

	public static Config get() {
		return instance;
	}

	static void load() {
		try {
			Config read = Files.exists(FILE) ? GSON.fromJson(Files.readString(FILE), Config.class) : null;
			instance = read != null ? read : new Config();
			instance.minutesPerRecording = Math.max(1, instance.minutesPerRecording);
			Files.createDirectories(FILE.getParent());
			Files.writeString(FILE, GSON.toJson(instance));
		} catch (Exception e) {
			instance = new Config();
			CheatRecorder.LOG.warn("Couldn't read {}, using the defaults", FILE, e);
		}
	}
}
