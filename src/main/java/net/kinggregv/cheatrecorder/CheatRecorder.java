package net.kinggregv.cheatrecorder;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CheatRecorder implements ModInitializer {
	public static final Logger LOG = LoggerFactory.getLogger("Cheat Recorder");

	@Override
	public void onInitialize() {
		// Before anyone can join, and after ServerReplay has read its own settings
		ServerLifecycleEvents.SERVER_STARTING.register(server -> {
			Config.load();
			Recorder.setUp();
			Cleaner.start();
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> Cleaner.stop());
		Moments.register();
	}
}
