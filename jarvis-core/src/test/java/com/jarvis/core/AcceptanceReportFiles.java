package com.jarvis.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reports belong to the test build by default, independently of the checkout's parent folders. */
final class AcceptanceReportFiles {
    private AcceptanceReportFiles() {}

    static Path write(String name, String content) throws IOException {
        return write(Path.of("").toAbsolutePath(), System.getProperty("jarvis.test.report-directory"), name, content);
    }

    static Path write(Path moduleDirectory, String configuredDirectory, String name, String content) throws IOException {
        Path directory = configuredDirectory == null || configuredDirectory.isBlank()
                ? moduleDirectory.resolve("target/acceptance-reports")
                : moduleDirectory.resolve(configuredDirectory);
        Files.createDirectories(directory);
        Path report = directory.resolve(name);
        Files.writeString(report, content);
        return report;
    }
}
