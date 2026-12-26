package net.kinggregv.cheatrecorder;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** Deletes old recordings, so that they never fill the disk. */
final class Cleaner {
	/** ServerReplay stops recording at 1 GB of free space; old recordings make room before that. */
	private static final long KEEP_FREE = 3L << 30;

	private static ScheduledExecutorService thread;

	private Cleaner() {
	}

	private record Recording(Path file, long size, long time) {
	}

	static void start() {
		List<Path> unfinished = Rescue.findUnfinished();
		thread = Executors.newSingleThreadScheduledExecutor(task -> {
			Thread t = new Thread(task, "Cheat Recorder cleaner");
			t.setDaemon(true);
			return t;
		});
		thread.execute(() -> unfinished.forEach(Rescue::finish));
		thread.scheduleWithFixedDelay(() -> {
			try {
				clean(Config.get());
			} catch (IOException | RuntimeException e) {
				CheatRecorder.LOG.warn("Couldn't delete old recordings", e);
			}
		}, 0, 5, TimeUnit.MINUTES);
	}

	static void stop() {
		if (thread != null) thread.shutdown();
	}

	private static void clean(Config config) throws IOException {
		if (!Files.isDirectory(Recorder.FOLDER)) return;
		List<Recording> recordings = finishedRecordings();
		long total = recordings.stream().mapToLong(Recording::size).sum();
		long limit = config.maxGigabytes > 0 ? (long) (config.maxGigabytes * (1L << 30)) : Long.MAX_VALUE;
		long oldest = config.keepDays > 0 ? System.currentTimeMillis() - TimeUnit.DAYS.toMillis(config.keepDays) : Long.MIN_VALUE;
		FileStore disk = Files.getFileStore(Recorder.FOLDER);
		for (Recording recording : recordings) {
			if (recording.time >= oldest && total <= limit && disk.getUsableSpace() >= KEEP_FREE) break;
			Files.deleteIfExists(recording.file);
			total -= recording.size;
			CheatRecorder.LOG.info("Deleted the old recording {}", recording.file);
		}
	}

	/** Oldest first. What is still being recorded is a folder, not a .zip. */
	private static List<Recording> finishedRecordings() throws IOException {
		List<Recording> found = new ArrayList<>();
		try (Stream<Path> files = Files.find(Recorder.FOLDER, 2, (file, info) -> info.isRegularFile() && file.toString().endsWith(".zip"))) {
			for (Path file : (Iterable<Path>) files::iterator) {
				BasicFileAttributes info = Files.readAttributes(file, BasicFileAttributes.class);
				found.add(new Recording(file, info.size(), info.lastModifiedTime().toMillis()));
			}
		}
		found.sort(Comparator.comparingLong(Recording::time));
		return found;
	}
}
