package dev.springlens.service.dialect;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Parsing and matching helpers shared by the {@link DatabaseDialect} implementations.
 *
 * <p>Centralising URL parsing guarantees that every dialect applies the same rules for control characters,
 * fragments, credentials, multiple hosts, ports and forbidden parameters, with identical error codes.</p>
 */
final class DialectSupport {

    private static final String LABEL = DatabaseDialect.DB_URL_LABEL;

    private static final String FORBIDDEN_PARAM_HINT =
            "Remove host-overriding, credential and driver-extension parameters from SPRINGLENS_DB_URL "
                    + "(use SPRINGLENS_DB_USER / SPRINGLENS_DB_PASSWORD for credentials).";

    private DialectSupport() {
    }

    /**
     * Host and optional port of a JDBC authority.
     *
     * @param host host name or IP literal (IPv6 without brackets)
     * @param port explicit port, or {@code null}
     */
    record HostPort(String host, Integer port) {
    }

    /**
     * Performs the checks common to every dialect and returns the trimmed URL.
     *
     * @param jdbcUrl raw URL
     * @param prefix expected JDBC prefix
     * @param dialectName dialect name used in messages
     * @return the trimmed URL
     * @throws SpringLensException code {@link ErrorCodes#INVALID_JDBC_URL}
     */
    static String requireUrl(String jdbcUrl, String prefix, String dialectName) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw invalid(LABEL + " is empty.");
        }
        String trimmed = jdbcUrl.trim();
        // Control characters are checked before anything else: a newline could otherwise hide a second
        // parameter list from a line-based reader while the driver still honours it.
        if (trimmed.chars().anyMatch(ch -> ch < 0x20 || ch == 0x7f)) {
            throw invalid(LABEL + " contains control characters.");
        }
        if (!trimmed.startsWith(prefix)) {
            throw invalid(LABEL + " is not a " + dialectName + " JDBC URL (expected prefix " + prefix + ").");
        }
        if (trimmed.indexOf('#') >= 0) {
            throw invalid(LABEL + " must not contain a fragment (#...).");
        }
        return trimmed;
    }

    /**
     * Parses the {@code //authority[/database][?query]} form (and optionally the bare
     * {@code database[?query]} form) found after the JDBC prefix.
     *
     * @param dialectName dialect name stored in the result
     * @param rest URL text after the prefix
     * @param allowBareDatabase {@code true} if {@code database[?query]} without host is accepted (PostgreSQL)
     * @param forbiddenKeys normalized forbidden query keys
     * @return the parsed URL
     * @throws SpringLensException codes {@link ErrorCodes#INVALID_JDBC_URL} or {@link ErrorCodes#FORBIDDEN_JDBC_PARAM}
     */
    static JdbcUrlInfo parseAuthorityForm(String dialectName, String rest, boolean allowBareDatabase,
            Set<String> forbiddenKeys) {
        if (!rest.startsWith("//")) {
            if (!allowBareDatabase) {
                throw invalid(LABEL + " must include a host for " + dialectName + " URLs (//host[:port]/database).");
            }
            int q = rest.indexOf('?');
            String database = q >= 0 ? rest.substring(0, q) : rest;
            Map<String, String> params = q >= 0 ? parseQuery(rest.substring(q + 1), forbiddenKeys) : Map.of();
            return new JdbcUrlInfo(dialectName, null, null, emptyToNull(database), params);
        }
        String afterSlashes = rest.substring(2);
        int authorityEnd = afterSlashes.length();
        int slash = afterSlashes.indexOf('/');
        int question = afterSlashes.indexOf('?');
        if (slash >= 0) {
            authorityEnd = slash;
        }
        if (question >= 0 && question < authorityEnd) {
            authorityEnd = question;
        }
        String authority = afterSlashes.substring(0, authorityEnd);
        String database = null;
        if (slash >= 0 && slash == authorityEnd) {
            int dbEnd = question > slash ? question : afterSlashes.length();
            database = emptyToNull(afterSlashes.substring(slash + 1, dbEnd));
        }
        HostPort hostPort = parseSingleAuthority(authority);
        Map<String, String> params = question >= 0 ? parseQuery(afterSlashes.substring(question + 1), forbiddenKeys) : Map.of();
        return new JdbcUrlInfo(dialectName, hostPort == null ? null : hostPort.host(),
                hostPort == null ? null : hostPort.port(), database, params);
    }

    /**
     * Parses an authority that must designate at most one host.
     *
     * @param authority authority text (may be blank, meaning an implicit {@code localhost})
     * @return the host and port, or {@code null} if the authority is blank
     * @throws SpringLensException code {@link ErrorCodes#INVALID_JDBC_URL}
     */
    static HostPort parseSingleAuthority(String authority) {
        if (authority.isBlank()) {
            return null;
        }
        if (authority.indexOf('@') >= 0) {
            throw invalid(LABEL + " must not contain credentials (user:password@host).");
        }
        if (authority.indexOf('(') >= 0 || authority.indexOf(')') >= 0 || authority.indexOf('=') >= 0) {
            // Key-value host syntaxes such as MySQL address=(host=...)(port=...) can list several hosts and
            // are not needed for a single local database.
            throw invalid(LABEL + " must use the plain host[:port] syntax.");
        }
        String[] hosts = authority.split(",", -1);
        if (hosts.length > 1) {
            throw new SpringLensException(ErrorCodes.INVALID_JDBC_URL,
                    "Multiple hosts are not supported in " + LABEL + ".",
                    "Use a single localhost or 127.0.0.1 host.");
        }
        return parseHostPort(hosts[0].trim());
    }

    /**
     * Parses {@code host}, {@code host:port}, {@code [ipv6]} or {@code [ipv6]:port}.
     *
     * @param hostPort host and optional port
     * @return the host (IPv6 without brackets) and port
     * @throws SpringLensException code {@link ErrorCodes#INVALID_JDBC_URL}
     */
    static HostPort parseHostPort(String hostPort) {
        if (hostPort.isBlank()) {
            throw invalid(LABEL + " contains an empty host.");
        }
        String host;
        String portPart = null;
        if (hostPort.startsWith("[")) {
            int close = hostPort.indexOf(']');
            if (close < 0) {
                throw invalid(LABEL + " contains an invalid IPv6 host.");
            }
            host = hostPort.substring(1, close);
            String remaining = hostPort.substring(close + 1);
            if (!remaining.isEmpty()) {
                if (!remaining.startsWith(":")) {
                    throw invalid(LABEL + " contains an invalid host/port.");
                }
                portPart = remaining.substring(1);
            }
        }
        else {
            int firstColon = hostPort.indexOf(':');
            int lastColon = hostPort.lastIndexOf(':');
            if (firstColon != lastColon) {
                throw invalid(LABEL + " contains an invalid host (bracket IPv6 addresses, e.g. [::1]).");
            }
            if (lastColon >= 0) {
                host = hostPort.substring(0, lastColon);
                portPart = hostPort.substring(lastColon + 1);
            }
            else {
                host = hostPort;
            }
        }
        if (host.isBlank()) {
            throw invalid(LABEL + " contains an empty host.");
        }
        return new HostPort(host, portPart == null ? null : parsePort(portPart));
    }

    /**
     * Parses a decimal TCP port.
     *
     * @param portPart port text
     * @return the port, between 1 and 65535
     * @throws SpringLensException code {@link ErrorCodes#INVALID_JDBC_URL}
     */
    static int parsePort(String portPart) {
        if (portPart.isEmpty() || portPart.length() > 5 || !portPart.chars().allMatch(ch -> ch >= '0' && ch <= '9')) {
            throw invalid(LABEL + " has an invalid port.");
        }
        int port = Integer.parseInt(portPart);
        if (port < 1 || port > 65535) {
            throw invalid(LABEL + " has an out-of-range port.");
        }
        return port;
    }

    /**
     * Parses an {@code &}-separated query string and refuses forbidden keys.
     *
     * @param query query text after {@code ?}
     * @param forbiddenKeys normalized forbidden keys
     * @return the parameters in declaration order (decoded)
     * @throws SpringLensException codes {@link ErrorCodes#INVALID_JDBC_URL} or {@link ErrorCodes#FORBIDDEN_JDBC_PARAM}
     */
    static Map<String, String> parseQuery(String query, Set<String> forbiddenKeys) {
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : query.split("&")) {
            if (pair.isBlank()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
            String rawValue = eq >= 0 ? pair.substring(eq + 1) : "";
            String key = decode(rawKey);
            String value = decode(rawValue);
            if (forbiddenKeys.contains(normalizeKey(key))) {
                throw new SpringLensException(ErrorCodes.FORBIDDEN_JDBC_PARAM,
                        LABEL + " must not use the parameter '" + key.trim() + "'.", FORBIDDEN_PARAM_HINT);
            }
            params.put(key, value);
        }
        return params;
    }

    /**
     * Normalizes a query key for comparison with the forbidden keys (trimmed, lower case, without {@code _}
     * and {@code -}), so that {@code loadBalanceHosts}, {@code load_balance_hosts} and {@code LOADBALANCEHOSTS}
     * are treated alike.
     *
     * @param key decoded key
     * @return the normalized key
     */
    static String normalizeKey(String key) {
        return key.trim().toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
    }

    private static String decode(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        }
        catch (IllegalArgumentException ex) {
            throw invalid(LABEL + " has an invalid query parameter.");
        }
    }

    /**
     * Builds an {@link ErrorCodes#INVALID_JDBC_URL} exception.
     *
     * @param message factual message
     * @return the exception
     */
    static SpringLensException invalid(String message) {
        return new SpringLensException(ErrorCodes.INVALID_JDBC_URL, message);
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * Splits a possibly qualified and quoted SQL name into upper-case segments ({@code "pg_catalog".pg_sleep}
     * becomes {@code [PG_CATALOG, PG_SLEEP]}).
     *
     * @param name SQL name, possibly {@code null}
     * @return the segments, empty if the name is {@code null} or blank
     */
    static List<String> nameSegments(String name) {
        List<String> segments = new ArrayList<>();
        if (name == null || name.isBlank()) {
            return segments;
        }
        StringBuilder current = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                }
                else {
                    current.append(ch);
                }
            }
            else if (ch == '"' || ch == '`') {
                quote = ch;
            }
            else if (ch == '.') {
                segments.add(current.toString().trim().toUpperCase(Locale.ROOT));
                current.setLength(0);
            }
            else {
                current.append(ch);
            }
        }
        segments.add(current.toString().trim().toUpperCase(Locale.ROOT));
        return segments;
    }

    /**
     * Returns the last segment of a qualified name, upper-cased.
     *
     * @param name SQL name, possibly {@code null}
     * @return the unqualified upper-case name, empty if none
     */
    static String unqualifiedName(String name) {
        List<String> segments = nameSegments(name);
        return segments.isEmpty() ? "" : segments.get(segments.size() - 1);
    }

    /**
     * Indicates whether the N leading key columns are exactly the N distinct foreign key columns, in any order.
     *
     * @param keyColumns index key columns in order (stopping at the first expression)
     * @param fkColumns foreign key columns
     * @param caseInsensitive {@code true} to compare names ignoring case (MySQL, Oracle unquoted identifiers)
     * @return {@code true} if the index supports the foreign key
     */
    static boolean leadingColumnsCover(List<String> keyColumns, List<String> fkColumns, boolean caseInsensitive) {
        if (keyColumns == null || fkColumns == null || fkColumns.isEmpty() || keyColumns.size() < fkColumns.size()) {
            return false;
        }
        Set<String> fkSet = new HashSet<>();
        for (String column : fkColumns) {
            if (column == null) {
                return false;
            }
            fkSet.add(caseInsensitive ? column.toUpperCase(Locale.ROOT) : column);
        }
        if (fkSet.size() != fkColumns.size()) {
            return false;
        }
        Set<String> leading = new HashSet<>();
        for (String column : keyColumns.subList(0, fkColumns.size())) {
            leading.add(caseInsensitive ? column.toUpperCase(Locale.ROOT) : column);
        }
        return leading.equals(fkSet);
    }

    /**
     * Extracts the leading plain key columns of a MySQL-style or Oracle-style index definition
     * ({@code KEY `idx` (`a`, `b`(10))}, {@code CREATE INDEX "I" ON "T" ("A", "B" DESC)}).
     *
     * <p>The key list is the first parenthesised group outside quotes. Parsing stops at the first part that
     * is not a plain column: a functional key part, or a column prefix length such as {@code b(10)} (InnoDB
     * cannot use a prefix index to support a foreign key).</p>
     *
     * @param definition index definition, possibly {@code null}
     * @return the leading key columns (never {@code null})
     */
    static List<String> parsePlainKeyColumns(String definition) {
        List<String> columns = new ArrayList<>();
        if (definition == null || definition.isBlank()) {
            return columns;
        }
        int open = indexOfUnquoted(definition, '(', 0);
        if (open < 0) {
            return columns;
        }
        int close = matchingParen(definition, open);
        if (close < 0) {
            return columns;
        }
        for (String rawPart : splitTopLevel(definition.substring(open + 1, close))) {
            String column = plainColumn(rawPart.trim());
            if (column == null) {
                break;
            }
            columns.add(column);
        }
        return columns;
    }

    private static String plainColumn(String part) {
        if (part.isEmpty() || part.startsWith("(")) {
            return null;
        }
        String name;
        int end;
        char first = part.charAt(0);
        if (first == '`' || first == '"') {
            StringBuilder sb = new StringBuilder();
            int i = 1;
            boolean closed = false;
            while (i < part.length()) {
                char ch = part.charAt(i);
                if (ch == first) {
                    if (i + 1 < part.length() && part.charAt(i + 1) == first) {
                        sb.append(ch);
                        i += 2;
                        continue;
                    }
                    closed = true;
                    break;
                }
                sb.append(ch);
                i++;
            }
            if (!closed) {
                return null;
            }
            name = sb.toString();
            end = i + 1;
        }
        else {
            int i = 0;
            while (i < part.length() && (Character.isLetterOrDigit(part.charAt(i)) || part.charAt(i) == '_'
                    || part.charAt(i) == '$' || part.charAt(i) == '#')) {
                i++;
            }
            if (i == 0) {
                return null;
            }
            name = part.substring(0, i);
            end = i;
        }
        String remainder = part.substring(end).trim().toUpperCase(Locale.ROOT);
        if (!remainder.isEmpty() && !remainder.equals("ASC") && !remainder.equals("DESC")) {
            return null;
        }
        return name;
    }

    private static int indexOfUnquoted(String text, char target, int from) {
        char quote = 0;
        for (int i = from; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                }
            }
            else if (ch == '`' || ch == '"' || ch == '\'') {
                quote = ch;
            }
            else if (ch == target) {
                return i;
            }
        }
        return -1;
    }

    private static int matchingParen(String text, int open) {
        int depth = 0;
        char quote = 0;
        for (int i = open; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                }
            }
            else if (ch == '`' || ch == '"' || ch == '\'') {
                quote = ch;
            }
            else if (ch == '(') {
                depth++;
            }
            else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static List<String> splitTopLevel(String content) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                }
            }
            else if (ch == '`' || ch == '"' || ch == '\'') {
                quote = ch;
            }
            else if (ch == '(') {
                depth++;
            }
            else if (ch == ')') {
                depth--;
            }
            else if (ch == ',' && depth == 0) {
                parts.add(content.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(content.substring(start));
        return parts;
    }

    /**
     * Indicates whether an error (or one of its chained {@link SQLException} causes) matches a SQLState prefix
     * or a vendor error code.
     *
     * @param error JDBC error, possibly {@code null}
     * @param sqlStates SQLState values to match exactly
     * @param vendorCodes vendor error codes to match
     * @return {@code true} if any error in the chain matches
     */
    static boolean matches(SQLException error, Set<String> sqlStates, Set<Integer> vendorCodes) {
        int guard = 0;
        Throwable current = error;
        while (current instanceof SQLException sql && guard++ < 10) {
            if ((sql.getSQLState() != null && sqlStates.contains(sql.getSQLState()))
                    || vendorCodes.contains(sql.getErrorCode())) {
                return true;
            }
            current = sql.getNextException() != null ? sql.getNextException() : sql.getCause();
        }
        return false;
    }
}
