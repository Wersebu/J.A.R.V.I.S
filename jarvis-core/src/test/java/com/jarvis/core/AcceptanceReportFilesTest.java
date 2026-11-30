package com.jarvis.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class AcceptanceReportFilesTest {
    @TempDir Path temporary;

    @Test void standaloneModuleWithoutSharedDirectoryStillExportsTheReport() throws Exception {
        Path module = Files.createDirectories(temporary.resolve("standalone-server/jarvis-core"));
        Path report = AcceptanceReportFiles.write(module, null, "result.json", "{\"passed\":true}\n");
        assertEquals(module.resolve("target/acceptance-reports/result.json"), report);
        assertEquals("{\"passed\":true}\n", Files.readString(report));
        assertFalse(Files.exists(temporary.resolve("SHARED")));
    }

    @Test void explicitlyConfiguredSharedOutputIsCreatedWithoutSearchingAncestors() throws Exception {
        Path module = Files.createDirectories(temporary.resolve("server/jarvis-core"));
        Path output = temporary.resolve("shared/validation");
        Path report = AcceptanceReportFiles.write(module, output.toString(), "result.json", "{}");
        assertEquals(output.resolve("result.json"), report);
        assertEquals("{}", Files.readString(report));
    }
}
