package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties;

class LogTailServiceTest {

    @TempDir
    Path tempDir;

    private SpringLensProperties properties;
    private LogTailService service;
    private Path logFile;

    @BeforeEach
    void setUp() throws IOException {
        properties = new SpringLensProperties();
        logFile = tempDir.resolve("app.log");
        Files.writeString(logFile, "line1\nline2\n", StandardCharsets.UTF_8);
        properties.setLogFile(logFile.toString());
        service = new LogTailService(properties);
    }

    @Test
    void snapshotThenReadNewReturnsOnlyLinesAppendedAfterTheSnapshot() throws IOException {
        LogTailService.LogSnapshot snapshot = service.snapshot();
        Files.writeString(logFile, "line3\nline4\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        LogTailService.ReadResult result = service.readNew(snapshot, 100, 10_000);

        assertThat(result.lines()).containsExactly("line3", "line4");
        assertThat(result.truncated()).isFalse();
        assertThat(snapshot.offset()).isEqualTo("line1\nline2\n".getBytes(StandardCharsets.UTF_8).length);
    }

    @Test
    void readNewReturnsEmptyWhenNothingWasAppended() {
        LogTailService.LogSnapshot snapshot = service.snapshot();

        LogTailService.ReadResult result = service.readNew(snapshot, 100, 10_000);

        assertThat(result.lines()).isEmpty();
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void readNewCapsTheNumberOfLinesAndFlagsTruncation() throws IOException {
        LogTailService.LogSnapshot snapshot = service.snapshot();
        Files.writeString(logFile, "l3\nl4\nl5\nl6\nl7\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        LogTailService.ReadResult result = service.readNew(snapshot, 2, 10_000);

        assertThat(result.lines()).containsExactly("l3", "l4");
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void readNewCapsTheNumberOfBytesAndFlagsTruncation() throws IOException {
        LogTailService.LogSnapshot snapshot = service.snapshot();
        Files.writeString(logFile, "abcdef\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        LogTailService.ReadResult result = service.readNew(snapshot, 100, 3);

        assertThat(result.lines()).containsExactly("abc");
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void readNewRestartsFromTheBeginningWhenTheFileWasTruncated() throws IOException {
        LogTailService.LogSnapshot snapshot = service.snapshot();
        Files.writeString(logFile, "new\n", StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);

        LogTailService.ReadResult result = service.readNew(snapshot, 100, 10_000);

        assertThat(result.lines()).containsExactly("new");
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void readNewRestartsFromTheBeginningWhenTheFileWasRotated() throws IOException {
        LogTailService.LogSnapshot snapshot = service.snapshot();
        Path rotated = tempDir.resolve("app.log.1");
        Files.move(logFile, rotated, StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(logFile, "after-rotation\n", StandardCharsets.UTF_8);
        // Only assertions on content matter if the filesystem reports a distinct fileKey.
        LogTailService.ReadResult result = service.readNew(snapshot, 100, 10_000);

        assertThat(result.lines()).containsExactly("after-rotation");
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void readNewNeverSplitsAMultiByteCharacterAtTheByteCap() throws IOException {
        LogTailService.LogSnapshot snapshot = service.snapshot();
        // "é" is 2 bytes in UTF-8; a 4 byte cap would cut the second "é" in half.
        Files.writeString(logFile, "aéé\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        LogTailService.ReadResult result = service.readNew(snapshot, 100, 4);

        assertThat(result.lines()).containsExactly("a" + (char) 0xE9);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void completeUtf8LengthDropsOnlyIncompleteTrailingSequences() {
        byte[] bytes = ("a" + (char) 0x20AC).getBytes(StandardCharsets.UTF_8); // 1 + 3 bytes
        assertThat(LogTailService.completeUtf8Length(bytes, 4)).isEqualTo(4);
        assertThat(LogTailService.completeUtf8Length(bytes, 3)).isEqualTo(1);
        assertThat(LogTailService.completeUtf8Length(bytes, 2)).isEqualTo(1);
        assertThat(LogTailService.completeUtf8Length(bytes, 1)).isEqualTo(1);
    }

    @Test
    void supportsSplitLinesWithCrLfAndMissingTrailingNewline() {
        assertThat(LogTailService.splitLines("a\r\nb\nc")).containsExactly("a", "b", "c");
        assertThat(LogTailService.splitLines("")).isEmpty();
        assertThat(LogTailService.splitLines(null)).isEmpty();
        assertThat(LogTailService.splitLines("\n\n")).containsExactly("", "");
    }

    @Test
    void snapshotFailsWithSpecificCodeWhenLogFileIsNotConfigured() {
        properties.setLogFile("  ");

        SpringLensException ex = catchThrowableOfType(service::snapshot, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("LOG_FILE_NOT_CONFIGURED");
        assertThat(service.isConfigured()).isFalse();
    }

    @Test
    void snapshotFailsWithSpecificCodeWhenLogFileDoesNotExist() {
        properties.setLogFile(tempDir.resolve("missing.log").toString());

        SpringLensException ex = catchThrowableOfType(service::snapshot, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("LOG_FILE_NOT_FOUND");
    }

    @Test
    void failsWhenLogFileIsDeletedBetweenSnapshotAndRead() throws IOException {
        LogTailService.LogSnapshot snapshot = service.snapshot();
        Files.delete(logFile);

        SpringLensException ex = catchThrowableOfType(
                () -> service.readNew(snapshot, 100, 10_000), SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("LOG_FILE_NOT_FOUND");
    }

    @Test
    void refusesDirectoryAsLogFile() {
        properties.setLogFile(tempDir.toString());

        SpringLensException ex = catchThrowableOfType(service::snapshot, SpringLensException.class);

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo("LOG_FILE_UNREADABLE");
    }
}
