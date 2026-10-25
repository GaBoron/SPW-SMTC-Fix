package io.github.gaboron.spwsmtcfix;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Properties;

/** Persist the one automatic-restart request before scheduling it, preventing restart loops. */
final class RestartPolicy {
    enum Action { AUTOMATIC, PROMPT, NONE }
    private final Path directory;

    RestartPolicy(Path directory) { this.directory = directory; }

    synchronized Action afterCheck(boolean repaired, String processKey) throws IOException {
        Path file = directory.resolve("restart.properties");
        var state = new Properties();
        if (Files.exists(file)) try (var input = Files.newInputStream(file)) { state.load(input); }
        String firstProcess = state.getProperty("first.restart.process");
        if (firstProcess == null) {
            state.setProperty("first.restart.process", processKey);
            save(state, file);
            return Action.AUTOMATIC;
        }
        if (!firstProcess.equals(processKey) && !Boolean.parseBoolean(state.getProperty("first.restart.completed"))) {
            state.setProperty("first.restart.completed", "true");
            save(state, file);
        }
        return repaired ? Action.PROMPT : Action.NONE;
    }

    private void save(Properties state, Path file) throws IOException {
        Files.createDirectories(directory);
        Path next = directory.resolve("restart.next.properties");
        try (var output = Files.newOutputStream(next)) { state.store(output, "SPW SMTC Fix restart state"); }
        try (var output = FileChannel.open(next, StandardOpenOption.WRITE)) { output.force(true); }
        Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
