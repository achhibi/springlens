package dev.springlens.service.dialect;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Structured view of a JDBC URL that a {@link DatabaseDialect} has parsed and syntactically validated.
 *
 * <p>The dialect only checks the syntax (prefix, single host, port range, no credentials, no
 * fragment, no forbidden query parameter). Deciding whether {@link #host()} is allowed (local scope)
 * is the responsibility of {@code LocalhostGuard}, so that the "local only" rule lives in one place.</p>
 *
 * @param dialectName name of the dialect that parsed the URL (see {@link DatabaseDialect#getName()})
 * @param host single host name or IP literal (IPv6 without brackets), or {@code null} when the driver
 *        implicitly connects to {@code localhost} (e.g. {@code jdbc:postgresql:app} or an empty authority)
 * @param port explicit port, or {@code null} when the driver default applies
 * @param database database, service name or SID, or {@code null} when absent
 * @param parameters query parameters in declaration order (raw keys, decoded values); never {@code null}
 */
public record JdbcUrlInfo(String dialectName, String host, Integer port, String database, Map<String, String> parameters) {

    /**
     * Canonical constructor: defensively copies the parameters.
     *
     * @param dialectName name of the dialect that parsed the URL
     * @param host single host, or {@code null} for an implicit {@code localhost}
     * @param port explicit port, or {@code null}
     * @param database database, service name or SID, or {@code null}
     * @param parameters query parameters, possibly {@code null}
     */
    public JdbcUrlInfo {
        parameters = parameters == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(parameters));
    }

    /**
     * Indicates whether the URL has no explicit host, in which case the driver connects to {@code localhost}.
     *
     * @return {@code true} if {@link #host()} is {@code null}
     */
    public boolean implicitLocalhost() {
        return host == null;
    }
}
