package net.kinggregv.cheatrecorder;

import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Turns what a crashed server was still recording into files Flashback can open. A running recording is a
 * folder, to which the last minutes are added every five minutes and when the player changes dimension.
 * ServerReplay has this too, but only since its version for Minecraft 26.2, and it also keeps empty ones.
 */
final class Rescue {
	private Rescue() {
	}

	/** To be called before anyone can join, when every folder is a left over one. */
	static List<Path> findUnfinished() {
		if (!Files.isDirectory(Recorder.FOLDER)) return List.of();
		try (Stream<Path> folders = Files.find(Recorder.FOLDER, 2, (folder, info) -> info.isDirectory()
				&& Files.isDirectory(folder.resolve("level_chunk_caches")))) {
			return folders.toList();
		} catch (IOException e) {
			CheatRecorder.LOG.warn("Couldn't look for recordings from before a crash", e);
			return List.of();
		}
	}

	static void finish(Path folder) {
		try {
			Path metadata = folder.resolve("metadata.json");
			Path previous = folder.resolve("metadata.json.old");
			if (!isComplete(metadata) && isComplete(previous)) Files.move(previous, metadata, StandardCopyOption.REPLACE_EXISTING);
			if (isComplete(metadata)) {
				Path unfinished = folder.resolveSibling(folder.getFileName() + ".zip.part");
				zip(folder, unfinished);
				Path file = folder.resolveSibling(folder.getFileName() + ".zip");
				Files.move(unfinished, file, StandardCopyOption.REPLACE_EXISTING);
				CheatRecorder.LOG.info("Saved the recording from before the crash: {}", file);
			}
			try (Stream<Path> files = Files.walk(folder)) {
				for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
			}
		} catch (IOException e) {
			CheatRecorder.LOG.warn("Couldn't save the recording from before the crash in {}", folder, e);
		}
	}

	private static boolean isComplete(Path metadata) {
		try {
			return Files.exists(metadata) && JsonParser.parseString(Files.readString(metadata)).isJsonObject();
		} catch (IOException | RuntimeException e) {
			return false;
		}
	}

	private static void zip(Path folder, Path target) throws IOException {
		try (OutputStream out = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(out); Stream<Path> files = Files.walk(folder)) {
			for (Path file : files.filter(Files::isRegularFile).toList()) {
				zip.putNextEntry(new ZipEntry(folder.relativize(file).toString().replace('\\', '/')));
				Files.copy(file, zip);
				zip.closeEntry();
			}
		}
	}
}
