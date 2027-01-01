package dev.springlens.service.dialect;

/**
 * Dialect-specific lexical rules that a SQL tokenizer must honour so that comments and literals are
 * recognised exactly as the target server will recognise them.
 *
 * <p>Getting these rules wrong is a security issue, not a cosmetic one: a keyword hidden in what the
 * tokenizer believes is a comment but the server executes (MySQL {@code /*! ... *}{@code /}) would
 * bypass the read-only validation.</p>
 *
 * @param dollarQuotedStrings PostgreSQL {@code $tag$ ... $tag$} string literals
 * @param escapeStringPrefix PostgreSQL {@code E'...'} literals where backslash escapes apply
 * @param backslashEscapesInStrings backslash escapes inside every {@code '...'} literal (MySQL/MariaDB default)
 * @param backtickQuotedIdentifiers {@code `identifier`} quoting (MySQL/MariaDB)
 * @param doubleQuotesAreStrings {@code "..."} may be a string literal (MySQL/MariaDB without {@code ANSI_QUOTES})
 * @param hashLineComments {@code #} starts a line comment (MySQL/MariaDB)
 * @param nestedBlockComments block comments nest (PostgreSQL)
 * @param executableComments {@code /*! ... *}{@code /} (and MariaDB {@code /*M! ... *}{@code /}) are executed by
 *        the server; a validator must refuse them rather than ignore them
 * @param alternativeQuoting Oracle {@code q'[...]'} alternative quoting literals
 * @param dashCommentRequiresWhitespace {@code --} only starts a comment when followed by whitespace, a control
 *        character or the end of input (MySQL/MariaDB); otherwise {@code 1--1} is an arithmetic expression
 * @param configurableBackslashEscapes whether backslash handling in plain quoted literals depends on a server
 *        setting ({@code standard_conforming_strings} for PostgreSQL, {@code NO_BACKSLASH_ESCAPES} for MySQL);
 *        a strict tokenizer must then refuse literals whose end differs between both interpretations
 */
public record LexerRules(
        boolean dollarQuotedStrings,
        boolean escapeStringPrefix,
        boolean backslashEscapesInStrings,
        boolean backtickQuotedIdentifiers,
        boolean doubleQuotesAreStrings,
        boolean hashLineComments,
        boolean nestedBlockComments,
        boolean executableComments,
        boolean alternativeQuoting,
        boolean dashCommentRequiresWhitespace,
        boolean configurableBackslashEscapes) {

    /** PostgreSQL lexical rules. */
    public static final LexerRules POSTGRESQL =
            new LexerRules(true, true, false, false, false, false, true, false, false, false, true);

    /** MySQL and MariaDB lexical rules (default {@code sql_mode}). */
    public static final LexerRules MYSQL =
            new LexerRules(false, false, true, true, true, true, false, true, false, true, true);

    /** Oracle lexical rules. */
    public static final LexerRules ORACLE =
            new LexerRules(false, false, false, false, false, false, false, false, true, false, false);
}
