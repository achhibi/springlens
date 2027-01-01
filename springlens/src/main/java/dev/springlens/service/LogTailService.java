package dev.springlens.service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.config.SpringLensProperties;

/**
 * Lit uniquement le contenu ajouté au fichier de log depuis un snapshot, en gérant la troncature
 * et la rotation. Les offsets sont des offsets d'octets dans le fichier.
 *
 * <p>La lecture est toujours bornée en nombre de lignes et d'octets ; le drapeau
 * {@code truncated} indique qu'une limite a été atteinte. Si le fichier a rétréci (troncature,
 * par exemple {@code copytruncate}) ou si sa clé de fichier a changé (rotation), la lecture
 * reprend depuis le début du nouveau fichier.</p>
 */
@Service
public class LogTailService {

    private static final Logger log = LoggerFactory.getLogger(LogTailService.class);

    /** Plafonds pour {@code trace_endpoint_sql}. */
    public static final int TRACE_MAX_LINES = 5_000;
    /** Plafond d'octets lus pour {@code trace_endpoint_sql}. */
    public static final int TRACE_MAX_BYTES = 4 * 1024 * 1024;
    /** Plafonds pour {@code debug_burst}. */
    public static final int DEBUG_MAX_LINES = 200;
    /** Plafond d'octets lus pour {@code debug_burst}. */
    public static final int DEBUG_MAX_BYTES = 2 * 1024 * 1024;
    /** Plafond de lignes lues pour {@code trace_endpoint_logs}. */
    public static final int LOG_TRACE_MAX_LINES = 5_000;
    /** Plafond d'octets lus pour {@code trace_endpoint_logs}. */
    public static final int LOG_TRACE_MAX_BYTES = 4 * 1024 * 1024;
    /** Plafond de lignes lues pour {@code diagnose_endpoint}. */
    public static final int DIAGNOSE_MAX_LINES = 2_000;
    /** Plafond d'octets lus pour {@code diagnose_endpoint}. */
    public static final int DIAGNOSE_MAX_BYTES = 2 * 1024 * 1024;
    /** Courte période de grâce pour que les appenders asynchrones vident leurs tampons après la réponse HTTP. */
    public static final long SETTLE_MILLIS = 100;

    private static final int HEAD_FINGERPRINT_BYTES = 256;

    private static final String LOG_FILE_HINT =
            "Set SPRINGLENS_LOG_FILE to the target application's log file (configure logging.file.name in the target) "
                    + "and make sure the file exists and is readable.";

    private final SpringLensProperties properties;

    /**
     * Crée le service de lecture de fichier de log.
     *
     * @param properties configuration SpringLens (chemin {@code SPRINGLENS_LOG_FILE})
     */
    public LogTailService(SpringLensProperties properties) {
        this.properties = properties;
    }

    /**
     * Position de fin de fichier capturée avant un appel.
     *
     * @param path chemin configuré du fichier de log
     * @param offset offset d'octets de fin de fichier au moment du snapshot
     * @param fileKey clé d'identité du fichier ({@link BasicFileAttributes#fileKey()}), ou {@code null}
     * @param size taille du fichier au moment du snapshot
     * @param headLength number of leading bytes covered by {@code headChecksum} (0 if unavailable)
     * @param headChecksum CRC32 of the first {@code headLength} bytes; append-only logs never change their
     *        head, so a different value means the path now points to another file (rotation detected even
     *        where no {@code fileKey} exists and where creation times are unreliable, such as Windows)
     */
    public record LogSnapshot(Path path, long offset, Object fileKey, long size, int headLength, long headChecksum) {

        /**
         * Creates a snapshot without head fingerprint (rotation is then detected through {@code fileKey}
         * and size only).
         *
         * @param path configured log file path
         * @param offset end-of-file byte offset
         * @param fileKey file identity key, or {@code null}
         * @param size file size at snapshot time
         */
        public LogSnapshot(Path path, long offset, Object fileKey, long size) {
            this(path, offset, fileKey, size, 0, 0L);
        }
    }

    /**
     * Lignes lues depuis un snapshot.
     *
     * @param lines lignes ajoutées (sans séparateurs de fin de ligne)
     * @param truncated {@code true} si la lecture a été plafonnée ou si le fichier a été modifié
     *        (rotation/troncature)
     */
    public record ReadResult(List<String> lines, boolean truncated) {
    }

    /**
     * Capture la position courante de fin de fichier. À appeler <strong>avant</strong> de
     * déclencher la requête HTTP.
     *
     * @return le snapshot de position
     * @throws SpringLensException codes {@link ErrorCodes#LOG_FILE_NOT_CONFIGURED},
     *         {@link ErrorCodes#LOG_FILE_NOT_FOUND} ou {@link ErrorCodes#LOG_FILE_UNREADABLE}
     */
    public LogSnapshot snapshot() {
        Path path = configuredPath();
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class);
        }
        catch (NoSuchFileException ex) {
            throw logFileNotFound(path);
        }
        catch (IOException ex) {
            throw new SpringLensException(ErrorCodes.LOG_FILE_UNREADABLE,
                    "Cannot read log file metadata (" + ex.getClass().getSimpleName() + ").",
                    LOG_FILE_HINT);
        }
        if (!attributes.isRegularFile()) {
            throw new SpringLensException(ErrorCodes.LOG_FILE_UNREADABLE,
                    "SPRINGLENS_LOG_FILE does not point to a regular file.", LOG_FILE_HINT);
        }
        int headLength = (int) Math.min(attributes.size(), HEAD_FINGERPRINT_BYTES);
        long checksum = 0L;
        if (headLength > 0) {
            Long head = headChecksum(path, headLength);
            if (head == null) {
                headLength = 0;
            }
            else {
                checksum = head;
            }
        }
        return new LogSnapshot(path, attributes.size(), attributes.fileKey(), attributes.size(), headLength,
                checksum);
    }

    /**
     * Lit les octets ajoutés depuis le snapshot, bornés par {@code maxLines} et {@code maxBytes}.
     * En cas de troncature (taille réduite) ou de rotation (clé de fichier modifiée), la lecture
     * reprend à l'offset 0.
     *
     * @param snapshot snapshot obtenu avant l'appel
     * @param maxLines nombre maximal de lignes retournées
     * @param maxBytes nombre maximal d'octets lus
     * @return les nouvelles lignes et l'indicateur de troncature
     * @throws SpringLensException codes {@link ErrorCodes#LOG_FILE_NOT_FOUND},
     *         {@link ErrorCodes#LOG_FILE_UNREADABLE} ou {@link ErrorCodes#LOG_READ_FAILED}
     */
    public ReadResult readNew(LogSnapshot snapshot, int maxLines, int maxBytes) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        Path path = snapshot.path();
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class);
        }
        catch (NoSuchFileException ex) {
            throw logFileNotFound(path);
        }
        catch (IOException ex) {
            throw new SpringLensException(ErrorCodes.LOG_FILE_UNREADABLE,
                    "Cannot read log file metadata (" + ex.getClass().getSimpleName() + ").",
                    LOG_FILE_HINT);
        }
        if (!attributes.isRegularFile()) {
            throw new SpringLensException(ErrorCodes.LOG_FILE_UNREADABLE,
                    "SPRINGLENS_LOG_FILE does not point to a regular file.", LOG_FILE_HINT);
        }
        long size = attributes.size();
        Object currentKey = attributes.fileKey();
        long start = snapshot.offset();
        boolean truncated = false;
        boolean rotated = false;
        if (currentKey != null && snapshot.fileKey() != null) {
            rotated = !currentKey.equals(snapshot.fileKey());
        }
        if (!rotated && snapshot.headLength() > 0) {
            // Same path, same size class: compare the head of the file with the one captured at snapshot time.
            Long head = size >= snapshot.headLength() ? headChecksum(path, snapshot.headLength()) : null;
            rotated = head == null || head != snapshot.headChecksum();
        }
        if (rotated || size < start) {
            // Rotation (new file) or truncation (copytruncate): read the new content from the beginning.
            // Content written to the previous file after the snapshot is lost, hence truncated = true.
            start = 0;
            truncated = true;
        }
        long available = size - start;
        int toRead = (int) Math.min(available, Math.max(0, maxBytes));
        truncated |= available > toRead;
        if (toRead <= 0) {
            return new ReadResult(List.of(), truncated);
        }

        byte[] bytes = new byte[toRead];
        int readTotal = 0;
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            long position = start;
            while (buffer.hasRemaining()) {
                int n = channel.read(buffer, position);
                if (n < 0) {
                    break;
                }
                if (n == 0) {
                    break;
                }
                position += n;
                readTotal += n;
            }
        }
        catch (NoSuchFileException ex) {
            throw logFileNotFound(path);
        }
        catch (IOException ex) {
            throw new SpringLensException(ErrorCodes.LOG_READ_FAILED,
                    "Cannot read log file (" + ex.getClass().getSimpleName() + ").", LOG_FILE_HINT);
        }

        if (available > toRead) {
            // The byte cap may cut a multi-byte UTF-8 sequence in two: drop the incomplete tail.
            readTotal = completeUtf8Length(bytes, readTotal);
        }
        String text = new String(bytes, 0, readTotal, StandardCharsets.UTF_8);
        List<String> lines = splitLines(text);
        if (lines.size() > maxLines) {
            lines = new ArrayList<>(lines.subList(0, Math.max(0, maxLines)));
            truncated = true;
        }
        return new ReadResult(List.copyOf(lines), truncated);
    }

    /**
     * Attend brièvement que les appenders de log asynchrones se vident après l'appel HTTP.
     * Une interruption restaure le drapeau d'interruption du thread et n'est pas propagée.
     */
    public void settle() {
        try {
            Thread.sleep(SETTLE_MILLIS);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.debug("Interrupted while waiting for log appenders to settle");
        }
    }

    /**
     * Indique si un fichier de log est configuré.
     *
     * @return {@code true} si {@code SPRINGLENS_LOG_FILE} est renseigné
     */
    public boolean isConfigured() {
        return properties.hasLogFile();
    }

    private Path configuredPath() {
        if (!properties.hasLogFile()) {
            throw new SpringLensException(ErrorCodes.LOG_FILE_NOT_CONFIGURED,
                    "SPRINGLENS_LOG_FILE is not configured; SQL logs cannot be read.", LOG_FILE_HINT);
        }
        String raw = properties.getLogFile().trim();
        try {
            return Path.of(raw);
        }
        catch (RuntimeException ex) {
            throw new SpringLensException(ErrorCodes.LOG_FILE_NOT_CONFIGURED,
                    "SPRINGLENS_LOG_FILE is not a valid path.", LOG_FILE_HINT);
        }
    }

    private static SpringLensException logFileNotFound(Path path) {
        return new SpringLensException(ErrorCodes.LOG_FILE_NOT_FOUND,
                "Log file does not exist: " + path + ".", LOG_FILE_HINT);
    }

    /**
     * CRC32 of the first {@code length} bytes of a file, or {@code null} if they cannot be read.
     */
    private static Long headChecksum(Path path, int length) {
        byte[] head = new byte[length];
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer buffer = ByteBuffer.wrap(head);
            long position = 0;
            while (buffer.hasRemaining()) {
                int n = channel.read(buffer, position);
                if (n <= 0) {
                    return null;
                }
                position += n;
            }
        }
        catch (IOException ex) {
            return null;
        }
        CRC32 crc = new CRC32();
        crc.update(head, 0, length);
        return crc.getValue();
    }

    /**
     * Returns the length of the longest prefix of {@code bytes[0..length)} that does not end in the middle of a
     * multi-byte UTF-8 sequence.
     */
    static int completeUtf8Length(byte[] bytes, int length) {
        int i = length - 1;
        int continuation = 0;
        while (i >= 0 && continuation < 3 && (bytes[i] & 0xC0) == 0x80) {
            i--;
            continuation++;
        }
        if (i < 0) {
            return length;
        }
        int lead = bytes[i] & 0xFF;
        int expected;
        if (lead >= 0xF0) {
            expected = 4;
        }
        else if (lead >= 0xE0) {
            expected = 3;
        }
        else if (lead >= 0xC0) {
            expected = 2;
        }
        else {
            expected = 1;
        }
        return continuation + 1 < expected ? i : length;
    }

    /**
     * Découpe un texte en lignes sur {@code \n}, en retirant un éventuel {@code \r} final. Un
     * dernier segment sans saut de ligne est conservé.
     */
    static List<String> splitLines(String text) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return lines;
        }
        int start = 0;
        int length = text.length();
        for (int i = 0; i < length; i++) {
            if (text.charAt(i) == '\n') {
                int end = i;
                if (end > start && text.charAt(end - 1) == '\r') {
                    end--;
                }
                lines.add(text.substring(start, end));
                start = i + 1;
            }
        }
        if (start < length) {
            int end = length;
            if (end > start && text.charAt(end - 1) == '\r') {
                end--;
            }
            lines.add(text.substring(start, end));
        }
        return lines;
    }
}
