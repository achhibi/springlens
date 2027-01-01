package dev.springlens.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.springlens.service.DbSchemaAnalyzer.IndexInfo;
import dev.springlens.service.DbSchemaAnalyzer.IndexParse;

class DbSchemaAnalyzerTest {

    private static IndexInfo index(String name, String definition) {
        return new IndexInfo(name, definition, false, true);
    }

    private static IndexInfo invalidIndex(String name, String definition) {
        return new IndexInfo(name, definition, false, false);
    }

    @Test
    void parsesPlainSingleAndCompositeIndexDefinitions() {
        IndexParse single = DbSchemaAnalyzer.parseIndexDefinition(
                "CREATE UNIQUE INDEX idx_users_email ON public.users USING btree (email)");
        assertThat(single.keyColumns()).containsExactly("email");
        assertThat(single.hasExpression()).isFalse();
        assertThat(single.partial()).isFalse();
        assertThat(single.hasInclude()).isFalse();

        IndexParse composite = DbSchemaAnalyzer.parseIndexDefinition(
                "CREATE INDEX idx_items_order ON public.order_items USING btree (order_id, product_id)");
        assertThat(composite.keyColumns()).containsExactly("order_id", "product_id");
        assertThat(composite.hasExpression()).isFalse();
        assertThat(composite.partial()).isFalse();
    }

    @Test
    void handlesQuotedIdentifiersModifiersExpressionsIncludeAndWhere() {
        IndexParse quoted = DbSchemaAnalyzer.parseIndexDefinition(
                "CREATE INDEX \"Idx\" ON public.\"OrderItems\" USING btree (\"OrderId\" DESC NULLS LAST, created_at) INCLUDE (status) WHERE (deleted_at IS NULL)");
        assertThat(quoted.keyColumns()).containsExactly("OrderId", "created_at");
        assertThat(quoted.hasExpression()).isFalse();
        assertThat(quoted.partial()).isTrue();
        assertThat(quoted.hasInclude()).isTrue();

        IndexParse expressionFirst = DbSchemaAnalyzer.parseIndexDefinition(
                "CREATE INDEX idx_lower ON public.users USING btree (lower(email), created_at)");
        assertThat(expressionFirst.keyColumns()).isEmpty();
        assertThat(expressionFirst.hasExpression()).isTrue();

        IndexParse expressionSecond = DbSchemaAnalyzer.parseIndexDefinition(
                "CREATE INDEX idx_mixed ON public.users USING btree (tenant_id, lower(email), created_at)");
        assertThat(expressionSecond.keyColumns()).containsExactly("tenant_id");
        assertThat(expressionSecond.hasExpression()).isTrue();
    }

    @Test
    void stripsCollateAndOrderingModifiersAndUnescapesQuotedNames() {
        IndexParse parse = DbSchemaAnalyzer.parseIndexDefinition(
                "CREATE INDEX i ON t USING btree (name COLLATE \"C\" DESC NULLS FIRST, \"a\"\"b\" ASC)");
        assertThat(parse.keyColumns()).containsExactly("name", "a\"b");
        assertThat(parse.hasExpression()).isFalse();
    }

    @Test
    void treatsOperatorClassesAsNonPlainColumns() {
        IndexParse parse = DbSchemaAnalyzer.parseIndexDefinition(
                "CREATE INDEX i ON t USING btree (code varchar_pattern_ops, tenant_id)");
        assertThat(parse.keyColumns()).isEmpty();
        assertThat(parse.hasExpression()).isTrue();
    }

    @Test
    void handlesNullBlankAndMalformedDefinitionsConservatively() {
        assertThat(DbSchemaAnalyzer.parseIndexDefinition(null).keyColumns()).isEmpty();
        assertThat(DbSchemaAnalyzer.parseIndexDefinition("  ").keyColumns()).isEmpty();
        IndexParse malformed = DbSchemaAnalyzer.parseIndexDefinition("CREATE INDEX i ON t USING btree (a, b");
        assertThat(malformed.keyColumns()).isEmpty();
        assertThat(malformed.hasExpression()).isTrue();
        IndexParse noUsing = DbSchemaAnalyzer.parseIndexDefinition("CREATE INDEX i ON t (a)");
        assertThat(noUsing.keyColumns()).isEmpty();
        assertThat(noUsing.hasExpression()).isTrue();
    }

    @Test
    void supportsSingleColumnForeignKeyWithAnyValidNonPartialIndex() {
        List<IndexInfo> indexes = List.of(
                index("idx_email", "CREATE UNIQUE INDEX idx_email ON public.users USING btree (email)"),
                index("idx_orders_user", "CREATE INDEX idx_orders_user ON public.orders USING btree (user_id)"));

        assertThat(DbSchemaAnalyzer.supportsForeignKey(List.of("user_id"), indexes)).isTrue();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(List.of("USER_ID"), indexes)).isFalse();
    }

    @Test
    void compositeForeignKeyIsSupportedByLeadingPrefixInAnyColumnOrder() {
        List<String> fk = List.of("tenant_id", "order_id");
        List<IndexInfo> exact = List.of(index("i1",
                "CREATE INDEX i1 ON public.lines USING btree (tenant_id, order_id)"));
        List<IndexInfo> reversed = List.of(index("i2",
                "CREATE INDEX i2 ON public.lines USING btree (order_id, tenant_id)"));
        List<IndexInfo> prefixWithExtra = List.of(index("i3",
                "CREATE INDEX i3 ON public.lines USING btree (order_id, tenant_id, created_at DESC)"));
        List<IndexInfo> wrongOrder = List.of(index("i4",
                "CREATE INDEX i4 ON public.lines USING btree (tenant_id, created_at, order_id)"));
        List<IndexInfo> tooShort = List.of(index("i5",
                "CREATE INDEX i5 ON public.lines USING btree (tenant_id)"));

        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, exact)).isTrue();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, reversed)).isTrue();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, prefixWithExtra)).isTrue();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, wrongOrder)).isFalse();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, tooShort)).isFalse();
    }

    @Test
    void partialInvalidExpressionAndIncludeOnlyIndexesDoNotSupportForeignKeys() {
        List<String> fk = List.of("order_id");
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, List.of(index("p",
                "CREATE INDEX p ON public.items USING btree (order_id) WHERE (deleted_at IS NULL)")))).isFalse();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, List.of(invalidIndex("inv",
                "CREATE INDEX inv ON public.items USING btree (order_id)")))).isFalse();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, List.of(index("expr",
                "CREATE INDEX expr ON public.items USING btree (lower(order_id::text))")))).isFalse();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, List.of(index("inc",
                "CREATE INDEX inc ON public.items USING btree (tenant_id) INCLUDE (order_id)")))).isFalse();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(List.of("tenant_id"), List.of(index("inc",
                "CREATE INDEX inc ON public.items USING btree (tenant_id) INCLUDE (order_id)")))).isTrue();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, List.of(index("mixed",
                "CREATE INDEX mixed ON public.items USING btree (tenant_id, order_id, lower(sku))")))).isFalse();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(List.of("tenant_id", "order_id"), List.of(index("mixed",
                "CREATE INDEX mixed ON public.items USING btree (order_id, tenant_id, lower(sku))")))).isTrue();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, List.of(index("exprfirst",
                "CREATE INDEX exprfirst ON public.items USING btree (lower(sku), order_id)")))).isFalse();
    }

    @Test
    void invalidIndexDoesNotHideAValidOneAndInputsAreValidated() {
        List<String> fk = List.of("order_id");
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, List.of(
                invalidIndex("dead", "CREATE INDEX dead ON public.items USING btree (order_id)"),
                index("live", "CREATE INDEX live ON public.items USING btree (order_id)")))).isTrue();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, List.of(
                index("other", "CREATE INDEX other ON public.items USING btree (product_id)")))).isFalse();

        assertThat(DbSchemaAnalyzer.supportsForeignKey(List.of(), List.of(index("i",
                "CREATE INDEX i ON t USING btree (a)")))).isFalse();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(null, List.of(index("i",
                "CREATE INDEX i ON t USING btree (a)")))).isFalse();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, null)).isFalse();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(fk, List.of())).isFalse();
        assertThat(DbSchemaAnalyzer.supportsForeignKey(List.of("a", "a"), List.of(index("i",
                "CREATE INDEX i ON t USING btree (a)")))).isFalse();
    }
}
