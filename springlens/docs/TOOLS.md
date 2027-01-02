# Contrat des outils MCP

SpringLens expose **quinze outils MCP** via Spring AI (`@Tool` / `@ToolParam`). Les descriptions d'outils et de paramètres
sont en anglais car elles sont lues par le modèle ; les réponses sont du **JSON compact** sérialisé par `ToolResults`.
Ce document décrit les paramètres, les réponses, les plafonds et les erreurs de chaque outil.

## Conventions communes

### Format d'erreur

Toute erreur métier est renvoyée sous la forme :

```json
{"error":"CODE","message":"Factual English message.","hint":"Optional remediation hint."}
```

- `error` : code stable de `ErrorCodes` (voir le [catalogue complet](#catalogue-des-codes-derreur)).
- `message` : message factuel en anglais, sans secret ni détail interne.
- `hint` : piste d'action optionnelle (absente si non fournie).

Une exception inattendue est journalisée sur `stderr` (jamais renvoyée) et donne :

```json
{"error":"INTERNAL_ERROR","message":"Unexpected internal error while running <outil>; see SpringLens stderr logs."}
```

### Paramètres HTTP communs (`trace_endpoint_sql`, `debug_burst`, `trace_endpoint_logs`, `diagnose_endpoint`)

| Paramètre | Règles |
|---|---|
| `method` | `GET`, `HEAD`, `OPTIONS` ou `POST` (insensible à la casse, normalisée en majuscules). Toute autre méthode → `METHOD_NOT_ALLOWED` ; valeur vide → `INVALID_HTTP_METHOD`. |
| `path` | Chemin relatif commençant par un **seul** `/` (query string acceptée). Vide, absolu, `//...`, antislash, caractères de contrôle → `INVALID_PATH`. |
| `headersJson` | Objet JSON optionnel nom → valeur scalaire (chaîne, nombre, booléen). Max 50 headers, valeur ≤ 8 192 caractères, JSON ≤ 32 768 caractères. Noms de headers HTTP valides, doublons insensibles à la casse refusés, headers pilotés par le client (`Host`, `Connection`, `Content-Length`, `Transfer-Encoding`, `Expect`, `Upgrade`, `Proxy-Connection`…) interdits. Les valeurs ne doivent contenir aucun caractère de contrôle (`< 0x20` ou `0x7f`, tabulation incluse) → `INVALID_HEADERS`. Les valeurs ne sont jamais renvoyées ni journalisées. |
| `body` | Brut, autorisé uniquement avec `POST` (`BODY_NOT_ALLOWED` sinon), ≤ 64 Kio UTF-8 (`BODY_TOO_LARGE`). `Content-Type: application/json` est ajouté par défaut si absent. |

Toute URL finale est revalidée par `LocalhostGuard` (`NON_LOCALHOST_BLOCKED`, `INVALID_URL`). Les redirections ne sont
jamais suivies.

When optional OAuth2 is enabled (`SPRINGLENS_OAUTH2_ENABLED=true`), target calls without an explicit `Authorization`
header acquire a bearer token through the browser Authorization Code + PKCE flow and send it as
`Authorization: Bearer <token>`. An explicit `Authorization` header in `headersJson` always takes precedence. Tokens
never appear in tool arguments, outputs or errors; a 401/403 is returned normally without retrying. Authorization and
token failures surface as `OAUTH2_CONFIGURATION_ERROR`, `OAUTH2_AUTHORIZATION_FAILED`,
`OAUTH2_AUTHORIZATION_TIMEOUT` or `OAUTH2_TOKEN_ERROR`. OAuth2 endpoints are revalidated at startup and on every
call; plaintext `http://` is accepted only for loopback hosts (`localhost`/`127.0.0.1`) while remote endpoints
require `https://`. The token is acquired before any trace lock, log snapshot or logger change and reused for the
request, so no refresh or browser flow runs under the lock.

### Plafonds

| Élément | Plafond |
|---|---|
| Filtres d'outils (`inspect_spring_context`, `trace_endpoint_logs`, `inspect_threads`, `inspect_loggers`, `inspect_db_stats`) | 500 caractères (`FILTER_TOO_LONG`) |
| `inspect_spring_context` | `beans` 300, `conditions` 100 par côté (filtre sur le message complet, message affiché 600 car.), `mappings` 200, `env` 300, `flyway` 200 |
| Réponse Actuator | 16 Mio |
| `trace_endpoint_sql` | 5 000 lignes / 4 Mio lus ; seuil N+1 : `count > 3` |
| `debug_burst` | 200 lignes / 2 Mio lus ; ligne tronquée à 2 000 caractères ; 2 tentatives de restauration |
| `explain_sql_query` | 100 nœuds détaillés (`nodesTruncated`) ; 100 `seqScans` (`seqScansTruncated`) ; 100 `warnings` (`warningsTruncated`) ; `seqScanCount` exact ; filtres tronqués à 400 caractères ; timeout SQL 30 s |
| `inspect_db_schema` | 100 tables détaillées ; 200 avertissements FK (`foreignKeyWarningsTruncated`) ; `default` 300 car. ; définition d'index 1 000 car. |
| Aperçu de réponse HTTP | 1 024 caractères après masquage ; 4 096 octets lus ; binaires omis |
| `trace_endpoint_logs` | 5 000 lignes / 4 Mio lus ; 200 entrées ; logger/message/ligne de pile 2 000 car. ; `rootCause` 500 car. ; pile 40 lignes par entrée |
| `diagnose_endpoint` | 2 000 lignes / 2 Mio lus ; 50 événements ; 20 causes racines (`rootCausesTruncated`) ; logger/message 2 000 car. ; `rootCause` d'événement 500 car. ; `rootCauses` 300 car. |
| `inspect_actuator_metrics` | 300 noms ; 50 mesures ; 20 tags en entrée (noms 100 car., valeurs 200 car.) ; 100 tags disponibles ; 200 valeurs par tag ; nom de métrique 200 car. ; description 1 000 car. ; `baseUnit`/nom de tag 100 car. ; valeurs 200 car. |
| `inspect_threads` | 200 threads détaillés ; 20 cycles ; 0–50 frames par thread (défaut 10) ; textes (noms, verrous, frames) 300 car. |
| `inspect_loggers` | 300 loggers ; noms 300 car. |
| `diagnose_setup` | fichier de log signalé peu récent après 15 min sans modification |
| `inspect_db_activity` | 200 sessions (`maxRows` 1–200, défaut 50) ; 100 arêtes de blocage ; SQL normalisé 2 000 car. ; métadonnées 100/200 car. |
| `inspect_db_stats` | 200 tables ; 200 index inutilisés (`unusedIndexesTruncated`) ; noms 200 car. |
| `inspect_top_queries` | 100 requêtes (`limit` 1–100, défaut 20) ; requête 2 000 car. ; timeout SQL 30 s |
| `suggest_indexes` | 20 suggestions ; 4 colonnes par suggestion ; raison 400 car. |

---

## 1. `inspect_spring_context`

Inspecte une section du contexte Spring Boot de l'application cible via Actuator.

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `section` | oui | `beans`, `conditions`, `mappings`, `env` ou `flyway` (insensible à la casse et aux espaces). |
| `filter` | non | Sous-chaîne insensible à la casse appliquée aux entrées projetées. Vide = pas de filtre. |

Le masquage (`SecretMasker`) est appliqué au payload Actuator **avant** filtrage et projection : un filtre ne peut pas
révéler la valeur ou la présence d'un secret.

### Réponses par section

Toutes les sections renvoient `section`, `filter` (uniquement si fourni), des compteurs et `truncated`.

**`beans`** (`/actuator/beans`)

```json
{
  "section": "beans",
  "filter": "order",
  "count": 1,
  "totalCount": 248,
  "matchedCount": 1,
  "truncated": false,
  "beans": [
    {
      "name": "orderService",
      "type": "com.example.OrderService",
      "scope": "singleton",
      "aliases": [],
      "dependencies": ["orderRepository"],
      "resource": "file [/app/classes/com/example/OrderService.class]"
    }
  ]
}
```

**`conditions`** (`/actuator/conditions`) — `counts` porte sur toutes les conditions correspondant au filtre,
`returned` sur celles effectivement renvoyées (100 max par côté) ; le filtre porte sur le `message` complet puis le
`message` affiché (raison exacte d'Actuator) est tronqué à 600 caractères.

```json
{
  "section": "conditions",
  "counts": {"positive": 128, "negative": 41},
  "returned": {"positive": 100, "negative": 41},
  "truncated": true,
  "positiveMatches": [
    {
      "source": "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
      "condition": "OnClassCondition",
      "message": "@ConditionalOnClass found required class 'javax.sql.DataSource'"
    }
  ],
  "negativeMatches": [
    {
      "source": "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration",
      "condition": "OnClassCondition",
      "message": "@ConditionalOnClass did not find required class 'org.flywaydb.core.Flyway'"
    }
  ]
}
```

**`mappings`** (`/actuator/mappings`)

```json
{
  "section": "mappings",
  "filter": "/api/orders",
  "count": 1,
  "totalCount": 42,
  "matchedCount": 1,
  "truncated": false,
  "mappings": [
    {
      "patterns": ["/api/orders/{id}"],
      "methods": ["GET"],
      "handler": "OrderController#getOrder(Long)",
      "handlerClass": "com.example.OrderController"
    }
  ]
}
```

**`env`** (`/actuator/env`) — les valeurs sensibles sont remplacées par `***MASKED***` ; les valeurs texte, leur
`origin` et le nom de `source` sont masqués **avant** application du filtre et avant sortie ; `value` est absent (null
JSON) quand la valeur n'est pas exposée par Actuator.

```json
{
  "section": "env",
  "filter": "datasource",
  "activeProfiles": ["local"],
  "defaultProfiles": ["default"],
  "count": 2,
  "totalCount": 412,
  "matchedCount": 2,
  "truncated": false,
  "properties": [
    {
      "source": "systemEnvironment",
      "key": "SPRING_DATASOURCE_URL",
      "value": "jdbc:postgresql://localhost:5432/orders",
      "origin": "System Environment Property \"SPRING_DATASOURCE_URL\""
    },
    {
      "source": "systemEnvironment",
      "key": "SPRING_DATASOURCE_PASSWORD",
      "value": "***MASKED***"
    }
  ]
}
```

**`flyway`** (`/actuator/flyway`) — `counts` porte sur toutes les migrations ; `failed` compte les états commençant
par `FAILED`. Si `contexts` est absent ou ne contient aucune migration exploitable, le projecteur retombe sur le
`flywayBeans` racine ; si les deux formes coexistent, `contexts` prime pour éviter les doublons.

```json
{
  "section": "flyway",
  "counts": {"migrations": 12, "failed": 0},
  "matchedCount": 12,
  "count": 12,
  "truncated": false,
  "migrations": [
    {
      "version": "1",
      "description": "create orders",
      "script": "V1__create_orders.sql",
      "type": "SQL",
      "state": "SUCCESS",
      "installedBy": "orders_app",
      "installedOn": "2026-01-15T10:00:00Z",
      "executionTime": 34,
      "installedRank": 1
    }
  ]
}
```

### Erreurs spécifiques

`INVALID_SECTION`, `FILTER_TOO_LONG` ; erreurs Actuator génériques (`ACTUATOR_ACCESS_DENIED`,
`ACTUATOR_ENDPOINT_NOT_FOUND`, `ACTUATOR_HTTP_ERROR`, `ACTUATOR_INVALID_RESPONSE`, `ACTUATOR_RESPONSE_TOO_LARGE`,
`TARGET_UNREACHABLE`, erreurs de `LocalhostGuard`).

---

## 2. `trace_endpoint_sql`

Appelle un endpoint de l'application cible et retourne le SQL journalisé entre la position du fichier de log prise
juste avant l'appel et celle prise juste après.

### Paramètres

`method`, `path`, `headersJson` (voir paramètres communs), `body` (brut, `POST` uniquement, ≤ 64 Kio).

### Déroulé

1. validation complète de la requête (`TargetHttpClient.prepare`) avant tout effet de bord ;
2. si OAuth2 est activé, `prepareAuthorization` complète le login navigateur avant le verrou ;
3. verrou exclusif `TraceCoordinator` ;
4. snapshot de fin de fichier de log ;
5. appel HTTP (4xx/5xx = résultat normal, échec transport → `httpError`) ;
6. attente de vidage (`settle`, 100 ms), lecture des nouvelles lignes (5 000 max / 4 Mio), extraction, normalisation et
   détection N+1.

### Réponse

| Champ | Description |
|---|---|
| `method`, `path` | Méthode normalisée et chemin masqué (`SecretMasker.maskText`). |
| `httpStatus` | Statut HTTP, ou `null` en échec transport. |
| `durationMs` | Durée de l'appel HTTP. |
| `httpError` | Présent si l'appel a échoué au niveau transport. |
| `sqlCount` | Nombre total de requêtes SQL détectées (doublons compris). |
| `distinctQueryCount` | Nombre de requêtes normalisées distinctes. |
| `nPlusOneThreshold` | Seuil d'alerte (`3` : alerte si exécutée strictement plus de 3 fois). |
| `nPlusOneAlerts[]` | `{sql, count}` pour chaque requête normalisée avec `count > 3`. |
| `queries[]` | `{sql, count}` pour toutes les requêtes distinctes, triées par `count` décroissant puis `sql` croissant. |
| `log` | `{linesRead, truncated, error?}` ; `error` contient `{code, message, hint?}` si la lecture du log a échoué après l'appel. |
| `responsePreview` | Aperçu textuel masqué et tronqué à 1 024 caractères (omis si vide). |
| `responsePreviewTruncated` | `true` si l'aperçu a été tronqué ou le corps binaire/trop volumineux. |

```json
{
  "method": "GET",
  "path": "/api/orders?page=0&size=20",
  "httpStatus": 200,
  "durationMs": 184,
  "sqlCount": 21,
  "distinctQueryCount": 2,
  "nPlusOneThreshold": 3,
  "nPlusOneAlerts": [
    {"sql": "select o1_0.id, o1_0.status from orders o1_0 where o1_0.customer_id = ?", "count": 20}
  ],
  "queries": [
    {"sql": "select o1_0.id, o1_0.status from orders o1_0 where o1_0.customer_id = ?", "count": 20},
    {"sql": "select c1_0.id, c1_0.name from customers c1_0 order by c1_0.id offset ? rows fetch first ? rows only", "count": 1}
  ],
  "log": {"linesRead": 48, "truncated": false},
  "responsePreview": "{\"content\":[...],\"page\":{\"size\":20,\"number\":0}}",
  "responsePreviewTruncated": true
}
```

Le SQL renvoyé est **toujours normalisé** (littéraux chaîne/numériques remplacés par `?`, commentaires supprimés) :
aucune valeur de donnée ne ressort.

### Erreurs spécifiques

Paramètres HTTP communs (`INVALID_HTTP_METHOD`, `METHOD_NOT_ALLOWED`, `INVALID_PATH`, `INVALID_HEADERS`,
`TOO_MANY_HEADERS`, `BODY_NOT_ALLOWED`, `BODY_TOO_LARGE`, `INVALID_URL`, `NON_LOCALHOST_BLOCKED`), erreurs de fichier
de log (`LOG_FILE_NOT_CONFIGURED`, `LOG_FILE_NOT_FOUND`, `LOG_FILE_UNREADABLE`, `LOG_READ_FAILED`). Seules les erreurs
avant l'appel échouent l'outil ; une erreur de lecture après l'appel est rapportée dans `log.error`.

---

## 3. `explain_sql_query`

Exécute `EXPLAIN` sur une requête PostgreSQL en lecture seule sur la base locale configurée.

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `sql` | oui | Une seule instruction `SELECT` ou `WITH ... SELECT` (point-virgule final optionnel), ≤ 100 000 caractères. |
| `analyze` | non | `true` : `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` (exécution réelle dans une transaction toujours annulée) ; `false`/absent : `EXPLAIN (FORMAT JSON)` (estimation seule). |

### Validation du SQL

`ReadOnlySqlValidator` (avec `SqlLexer`) accepte exactement une instruction `SELECT` ou un `WITH` se terminant par un
`SELECT` de premier niveau, et refuse :

- SQL vide → `EMPTY_SQL` ; NUL ou parenthèses déséquilibrées → `INVALID_SQL` ; trop long → `SQL_TOO_LONG` ;
- plusieurs instructions → `MULTI_STATEMENT_NOT_ALLOWED` ; autre chose que `SELECT`/`WITH ... SELECT` →
  `ONLY_SELECT_ALLOWED` ;
- mots-clés interdits (`INSERT`, `UPDATE`, `DELETE`, `DROP`, `ALTER`, `TRUNCATE`, `GRANT`, `REVOKE`, `CREATE`, `MERGE`,
  `COPY`, `VACUUM`, `DO`, `LOCK`, `BEGIN`, `COMMIT`, `ROLLBACK`, `INTO`, `CALL`, etc.) → `FORBIDDEN_SQL_KEYWORD` ;
- `FOR UPDATE` / `FOR SHARE` / `FOR NO KEY UPDATE` / `FOR KEY SHARE` → `FORBIDDEN_LOCKING_CLAUSE` ;
- fonctions à effet de bord (`nextval`, `setval`, `pg_terminate_backend`, `pg_cancel_backend`, `pg_read_file`,
  `lo_import`, `dblink`, `pg_stat_reset*`, `pg_advisory*_lock*`, `pg_try_advisory*_lock*`, `pg_sleep`, `pg_sleep_for`,
  `pg_sleep_until`, `set_config`, etc., y compris sous forme qualifiée `pg_catalog.pg_sleep(...)` ou entre guillemets)
  → `FORBIDDEN_SQL_FUNCTION`.

Les mots-clés situés dans des commentaires, chaînes ou identifiants quotés sont ignorés. L'exécution a lieu dans
`ReadOnlyJdbcExecutor` (connexion neuve, `readOnly=true`, `autoCommit=false`, timeout 30 s, `rollback()` et `close()`
garantis).

### Réponse

| Champ | Description |
|---|---|
| `analyze` | Valeur effective du mode demandé. |
| `planningTimeMs` | `Planning Time` PostgreSQL si présent. |
| `executionTimeMs` | `Execution Time` si `analyze=true` et présent dans la sortie. |
| `estimatedCost` | `{startup?, total?}` du nœud racine. |
| `estimatedRows` | `Plan Rows` du nœud racine (arrondi). |
| `rowsScanned` | (`analyze=true` seulement) somme de `Actual Rows * Actual Loops` sur les nœuds de lecture (`Seq Scan`, `Index Scan`, `Index Only Scan`, `Bitmap Heap Scan`, `Tid Scan`, `Tid Range Scan`, `Sample Scan`, `Foreign Scan`). |
| `buffers` | (`analyze=true` seulement, si présents) compteurs du nœud racine : `sharedHit`, `sharedRead`, `sharedDirtied`, `sharedWritten`, `localHit`, `localRead`, `localDirtied`, `localWritten`, `tempRead`, `tempWritten`. |
| `seqScans[]` | Un objet par `Seq Scan`, 100 max : `relation?`, `alias?`, `filter?`, `planRows?`, `totalCost?`, et avec `analyze` `actualRows?`, `actualLoops?`, `actualTotalTime?`, `rowsRemovedByFilter?`. |
| `seqScansTruncated`, `seqScanCount` | Indique si l'arbre contient plus de 100 `Seq Scan` ; `seqScanCount` est le total exact sur tout l'arbre. |
| `warnings[]` | Message textuel par `Seq Scan`, 100 max. `warningsTruncated` indique un dépassement du plafond. |
| `nodes[]` | Nœuds aplatis en pré-ordre, profondeur incluse, 100 max. Champs : `nodeType?`, `depth`, `relation?`, `alias?`, `indexName?`, `startupCost?`, `totalCost?`, `planRows?`, `planWidth?`, `filter?` (tronqué à 400 car.) et avec `analyze` `actualStartupTime?`, `actualTotalTime?`, `actualRows?`, `actualLoops?`, `rowsRemovedByFilter?`. |
| `nodesTruncated`, `nodeCount` | Indique si l'arbre dépasse 100 nœuds ; `nodeCount` est le total exact. |
| `sql` | Requête normalisée (littéraux → `?`). |

Si `analyze=true` mais que la sortie ne contient pas `Execution Time`, le résultat est traité comme une estimation
seule.

```json
{
  "analyze": true,
  "planningTimeMs": 0.42,
  "executionTimeMs": 12.81,
  "estimatedCost": {"startup": 10.5, "total": 18.2},
  "estimatedRows": 120,
  "rowsScanned": 120,
  "buffers": {"sharedHit": 14, "sharedRead": 2},
  "seqScans": [
    {
      "relation": "orders",
      "alias": "o1_0",
      "filter": "(status = 'ACTIVE'::text)",
      "planRows": 120,
      "totalCost": 18.2,
      "actualRows": 120,
      "actualLoops": 1,
      "actualTotalTime": 0.95
    }
  ],
  "seqScansTruncated": false,
  "seqScanCount": 1,
  "warnings": ["Seq Scan on 'orders' (alias o1_0) read 120 rows in 0.95 ms (cost 18.2); consider an index on the filtered column(s) if this query is frequent."],
  "warningsTruncated": false,
  "nodes": [
    {"nodeType": "Seq Scan", "depth": 0, "relation": "orders", "alias": "o1_0", "startupCost": 0.0, "totalCost": 18.2, "planRows": 120, "planWidth": 64, "filter": "(status = 'ACTIVE'::text)", "actualStartupTime": 0.01, "actualTotalTime": 0.95, "actualRows": 120, "actualLoops": 1}
  ],
  "nodesTruncated": false,
  "nodeCount": 1,
  "sql": "select * from orders where status = ? order by created_at desc"
}
```

### Erreurs spécifiques

Validation SQL ci-dessus ; `DB_NOT_CONFIGURED`, `DB_UNREACHABLE`, `DB_ERROR` (y compris erreurs PostgreSQL avec
`SQLState`), `EXPLAIN_NO_RESULT`, `INVALID_EXPLAIN_OUTPUT`, erreurs de `LocalhostGuard`.

---

## 4. `inspect_db_schema`

Inspecte le schéma PostgreSQL local en lecture seule.

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `tableFilter` | non | Sous-chaîne insensible à la casse sur `table` ou `schema.table`. Vide = toutes les tables. Filtre appliqué en Java, jamais concaténé au SQL. |

### Réponse

| Champ | Description |
|---|---|
| `tableFilter` | Présent si un filtre est fourni. |
| `counts` | `tablesTotal`, `tablesMatched`, `tablesReturned`, `foreignKeys`, `foreignKeysWithoutIndex`. |
| `truncated` | `true` si `tablesMatched > 100`. |
| `tables[]` | Jusqu'à 100 tables : `schema`, `table`, `columns[]` (`name`, `type`, `nullable`, `default?` tronqué à 300 car., `primaryKey`), `foreignKeys[]` (`name`, `columns[]`, `references{schema,table,columns[]}`, `hasSupportingIndex`), `indexes[]` (`name`, `columns[]`, `unique`, `valid`, `partial`, `expression`, `include?`, `definition?` tronquée à 1 000 car.). |
| `foreignKeyWarningsTruncated` | `true` si `counts.foreignKeysWithoutIndex > 200` ; `counts.foreignKeysWithoutIndex` reste exact. |
| `foreignKeyWarnings[]` | Jusqu'à 200 avertissements `MISSING_FK_INDEX` calculés sur **toutes** les tables : `code`, `schema`, `table`, `constraint`, `columns[]`, `message`. |

```json
{
  "tableFilter": "order",
  "counts": {
    "tablesTotal": 12,
    "tablesMatched": 2,
    "tablesReturned": 2,
    "foreignKeys": 14,
    "foreignKeysWithoutIndex": 1
  },
  "truncated": false,
  "tables": [
    {
      "schema": "public",
      "table": "orders",
      "columns": [
        {"name": "id", "type": "bigint", "nullable": false, "primaryKey": true},
        {"name": "customer_id", "type": "bigint", "nullable": false, "primaryKey": false}
      ],
      "foreignKeys": [
        {
          "name": "fk_orders_customer",
          "columns": ["customer_id"],
          "references": {"schema": "public", "table": "customers", "columns": ["id"]},
          "hasSupportingIndex": false
        }
      ],
      "indexes": [
        {"name": "orders_pkey", "columns": ["id"], "unique": true, "valid": true, "partial": false, "expression": false, "definition": "CREATE UNIQUE INDEX orders_pkey ON public.orders USING btree (id)"}
      ]
    }
  ],
  "foreignKeyWarnings": [
    {
      "code": "MISSING_FK_INDEX",
      "schema": "public",
      "table": "orders",
      "constraint": "fk_orders_customer",
      "columns": ["customer_id"],
      "message": "Foreign key 'fk_orders_customer' on 'public.orders' has no valid, non-partial index whose leading columns cover (customer_id); add one to keep joins and parent deletes/updates fast."
    }
  ]
}
```

Règle d'index de support : index `valid=true`, non partiel, dont les **N premières colonnes clés** sont exactement
les N colonnes de la FK (ordre indifférent). Les expressions, colonnes `INCLUDE` et prédicats `WHERE` ne comptent pas.

### Erreurs spécifiques

`DB_NOT_CONFIGURED`, `DB_UNREACHABLE`, `DB_ERROR`, erreurs de `LocalhostGuard`.

---

## 5. `debug_burst`

Élève temporairement un logger à `DEBUG` ou `TRACE` via Actuator, appelle un endpoint de la cible, capture les
nouvelles lignes de log, puis **restaure toujours** le niveau configuré d'origine.

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `loggerName` | oui | Nom de logger (≤ 255 caractères, sans espace, caractère de contrôle, `/`, `\`, `?`, `#`, `%`). |
| `level` | oui | `DEBUG` ou `TRACE` uniquement (insensible à la casse). |
| `method`, `path`, `headersJson` | oui / oui / non | Voir paramètres HTTP communs. |

Aucun corps n'est accepté : `method` peut être `POST`, mais le corps envoyé est toujours vide.

### Déroulé et garanties

1. validation de `loggerName` (`INVALID_LOGGER_NAME`), `level` (`INVALID_LOG_LEVEL`) et de la requête (`prepare`) ;
2. verrou exclusif `TraceCoordinator` ;
3. `GET /actuator/loggers/{name}` — si cette lecture échoue, aucune modification n'a eu lieu et l'outil renvoie une
   erreur ;
4. `restoreArmed = true` **avant** le `POST /actuator/loggers/{name}` ;
5. `POST` du nouveau niveau (`LOGGER_LEVEL_REJECTED` sur HTTP 400), snapshot du log, appel HTTP, `settle`, lecture des
   nouvelles lignes (200 max / 2 Mio) ;
6. dans un `finally` : `POST` du `configuredLevel` d'origine exact (y compris `null` pour « hérité »), `GET` de
   vérification, seconde tentative en cas d'écart ou d'erreur. Un échec définitif est journalisé en `ERROR` sur
   `stderr` et exposé dans la réponse.

### Réponse

| Champ | Description |
|---|---|
| `loggerName`, `requestedLevel` | Valeurs validées/normalisées. |
| `originalConfiguredLevel`, `originalEffectiveLevel` | Niveaux avant modification (`null` si hérité). |
| `method`, `path` | Méthode normalisée et chemin masqué. |
| `httpStatus` | Statut HTTP de l'appel cible, ou `null` (échec transport ou appel non exécuté). |
| `durationMs`, `httpError?` | Présents si l'appel cible a été exécuté. |
| `lineCount`, `lines[]`, `truncated`, `lineTruncated` | Lignes capturées (masquées, ≤ 2 000 caractères chacune) ; `truncated` = plafond lignes/octets atteint ; `lineTruncated` = au moins une ligne raccourcie. |
| `levelRestored`, `restoreAttempts`, `restoreError?` | Résultat de la restauration vérifiée. |
| `error?`, `message?`, `hint?` | Si une erreur survient après l'armement de la restauration (ex. `POST` refusé, erreur de log, échec transport HTTP n'est pas une erreur), l'erreur est rapportée dans ces champs sans masquer l'état de restauration. |

```json
{
  "loggerName": "com.example.OrderService",
  "requestedLevel": "DEBUG",
  "originalConfiguredLevel": null,
  "originalEffectiveLevel": "INFO",
  "method": "GET",
  "path": "/api/orders/42",
  "httpStatus": 200,
  "durationMs": 53,
  "lineCount": 3,
  "truncated": false,
  "lines": [
    "2026-01-15T10:20:30.123Z DEBUG 1234 --- [orders] [http-nio-8080-exec-1] c.e.OrderService : loading order 42",
    "2026-01-15T10:20:30.140Z DEBUG 1234 --- [orders] [http-nio-8080-exec-1] c.e.OrderService : coupon discount computed"
  ],
  "lineTruncated": false,
  "levelRestored": true,
  "restoreAttempts": 1
}
```

### Erreurs spécifiques

`INVALID_LOGGER_NAME`, `INVALID_LOG_LEVEL`, paramètres HTTP communs, `LOGGER_NOT_FOUND`, `LOGGER_LEVEL_REJECTED`,
erreurs Actuator, erreurs de fichier de log (`LOG_FILE_NOT_CONFIGURED`, `LOG_FILE_NOT_FOUND`, `LOG_FILE_UNREADABLE`,
`LOG_READ_FAILED` — ces dernières sont exposées dans `error`/`message` après restauration).

## 6. `trace_endpoint_logs`

Appelle un endpoint de l'application cible et lit les nouvelles lignes du fichier de log
(snapshot → appel → settle → lecture du delta), sans modifier aucun niveau de logger.

### Paramètres

`method`, `path`, `headersJson`, `body` (voir paramètres HTTP communs), plus :

| Nom | Requis | Description |
|---|---|---|
| `levelFilter` | non | Niveau **minimal** : `TRACE`, `DEBUG`, `INFO`, `WARN`, `ERROR` ou `FATAL` (insensible à la casse). Toute autre valeur → `INVALID_LEVEL_FILTER`. |
| `loggerFilter` | non | Sous-chaîne insensible à la casse sur le nom du logger (≤ 500 caractères, sinon `FILTER_TOO_LONG`). |
| `includeStackTrace` | non | `true` pour inclure les lignes de continuation (piles) et `rootCause` par entrée ; `false` par défaut. |

### Déroulé

1. validation complète de la requête (`TargetHttpClient.prepare`), de `levelFilter` et de `loggerFilter` avant le
   verrou et avant toute lecture du fichier de log ;
2. verrou exclusif `TraceCoordinator` ;
3. snapshot de fin du fichier de log, appel HTTP, `settle` (100 ms), lecture des seules lignes ajoutées (plafond
   5 000 lignes / 4 Mio) ;
4. analyse par `LogLineParser` (formats Spring Boot/Logback, `LEVEL [thread] logger : message`,
   `LEVEL logger - message` ; une ligne non reconnue devient une entrée `OTHER` ; séquences ANSI retirées), filtrage par
   niveau minimal et logger, masquage/troncature à la projection, plafonnement à 200 entrées.

Un statut HTTP 4xx/5xx est un résultat normal ; une erreur de transport est signalée dans `httpError`. Une erreur de
lecture du log après l'appel est journalisée en `WARN` et exposée dans `log.error` sans masquer le résultat HTTP.

### Réponse

| Champ | Description |
|---|---|
| `method`, `path` | Méthode normalisée et chemin masqué. |
| `httpStatus` | Statut HTTP, ou `null` en échec transport. |
| `durationMs`, `httpError?` | Durée de l'appel ; `httpError` seulement en échec transport. |
| `levelFilter?`, `loggerFilter?` | Présents uniquement si fournis (niveau normalisé en majuscules, filtre nettoyé). |
| `includeStackTrace` | Booléen effectif. |
| `log` | `{linesRead, truncated, error?}` ; `error` contient `{code, message, hint?}` si la lecture du log a échoué après l'appel. |
| `totalCount` | Nombre total d'entrées analysées (avant filtres). |
| `matchedCount` | Nombre d'entrées retenues par `levelFilter`/`loggerFilter`. |
| `count` | Nombre d'entrées renvoyées (≤ 200). |
| `truncated` | `true` si `log.truncated` ou si `matchedCount > 200`. |
| `lineTruncated` | `true` si au moins un champ texte d'une entrée renvoyée a été tronqué. |
| `counts` | Compteurs sur **toutes** les entrées analysées (avant filtres) : `{trace, debug, info, warn, error, other}` ; `ERROR` et `FATAL` sont regroupés dans `error`, le reste dans `other`. |
| `entries[]` | `timestamp?` (masqué), `level`, `logger?` (masqué, ≤ 2 000 car.), `message` (masqué, ≤ 2 000 car.), `stackTrace[]?` (si `includeStackTrace=true`, ≤ 40 lignes par entrée, chaque ligne masquée/≤ 2 000 car.), `stackTraceTruncated?` (présent et `true` si la pile dépassait 40 lignes), `rootCause?` (si `includeStackTrace=true`, masqué, ≤ 500 car.). |
| `responsePreview?`, `responsePreviewTruncated?` | Présents uniquement si l'aperçu de la réponse est non vide. |

```json
{
  "method": "GET",
  "path": "/api/orders/42",
  "httpStatus": 500,
  "durationMs": 37,
  "levelFilter": "WARN",
  "loggerFilter": "OrderService",
  "includeStackTrace": true,
  "log": {"linesRead": 12, "truncated": false},
  "totalCount": 5,
  "matchedCount": 1,
  "count": 1,
  "truncated": false,
  "lineTruncated": false,
  "counts": {"trace": 0, "debug": 0, "info": 3, "warn": 1, "error": 1, "other": 0},
  "entries": [
    {
      "timestamp": "2026-01-15T10:20:30.123Z",
      "level": "WARN",
      "logger": "com.example.OrderService",
      "message": "Order 42 not payable",
      "stackTrace": ["at com.example.OrderService.pay(OrderService.java:88)"],
      "rootCause": "java.lang.IllegalStateException: already paid"
    }
  ],
  "responsePreview": "{\"error\":\"conflict\"}",
  "responsePreviewTruncated": false
}
```

### Erreurs spécifiques

Paramètres HTTP communs, `INVALID_LEVEL_FILTER`, `FILTER_TOO_LONG`, erreurs de fichier de log
(`LOG_FILE_NOT_CONFIGURED`, `LOG_FILE_NOT_FOUND`, `LOG_FILE_UNREADABLE`, `LOG_READ_FAILED`). Seules les erreurs avant
l'appel (validation, snapshot) échouent l'outil ; une erreur de lecture après l'appel est rapportée dans `log.error`.

## 7. `diagnose_endpoint`

Diagnostique une seule requête HTTP en combinant l'appel cible, le SQL des logs (Hibernate/datasource-proxy), les
événements `WARN`/`ERROR`/`FATAL` et les causes racines d'exceptions. Ne modifie aucun niveau de logger.

### Paramètres

`method`, `path`, `headersJson`, `body` (voir paramètres HTTP communs), plus :

| Nom | Requis | Description |
|---|---|---|
| `includeSql` | non | `true` par défaut : inclut la section `sql`. |
| `includeLogs` | non | `true` par défaut : inclut la section `logs`. |

Lorsque `includeSql` et `includeLogs` sont tous deux `false`, aucune lecture du fichier de log n'a lieu et le champ
`log` est absent ; `SPRINGLENS_LOG_FILE` n'est pas requis. Sinon, le snapshot du log est pris avant l'appel, la lecture
est plafonnée à 2 000 lignes / 2 Mio, et une erreur de lecture après l'appel est exposée dans `log.error`. Un statut
HTTP 4xx/5xx est un résultat normal ; seule une erreur de transport alimente `httpError`.

### Réponse

| Champ | Description |
|---|---|
| `method`, `path` | Méthode normalisée et chemin masqué. |
| `httpStatus` | Statut HTTP, ou `null` en échec transport. |
| `durationMs`, `httpError?` | Durée de l'appel ; `httpError` seulement en échec transport. |
| `log` | Présent uniquement si `includeSql` ou `includeLogs` est vrai : `{linesRead, truncated, error?}` ; `error` contient `{code, message, hint?}` si la lecture du log a échoué après l'appel. |
| `sql` | Présent si `includeSql=true` : `{sqlCount, distinctQueryCount, nPlusOneThreshold, nPlusOneAlerts[], queries[]}`. `nPlusOneThreshold` vaut `3` (alerte si `count > 3`) ; `nPlusOneAlerts[]` contient `{sql, count}` ; `queries[]` contient `{sql, count}` trié par `count` décroissant puis `sql` croissant. Le SQL est normalisé (littéraux → `?`). |
| `logs` | Présent si `includeLogs=true` : `{counts, count, truncated, lineTruncated, rootCausesTruncated, events[], rootCauses[]}`. |
| `logs.counts` | `{trace, debug, info, warn, error, other}` sur toutes les entrées analysées (`ERROR` et `FATAL` regroupés dans `error`, le reste dans `other`). |
| `logs.events[]` | Jusqu'à 50 événements de sévérité ≥ `WARN` (`WARN`, `ERROR`, `FATAL`), dans l'ordre du fichier : `level`, `timestamp?` (masqué), `logger?` (masqué, ≤ 2 000 car.), `message` (masqué, ≤ 2 000 car.), `rootCause?` (masqué, ≤ 500 car.). |
| `logs.count`, `logs.truncated` | `count` = nombre d'événements renvoyés (≤ 50) ; `truncated` = `true` si plus de 50 événements. |
| `logs.lineTruncated` | `true` si un champ texte d'un événement renvoyé a été tronqué. |
| `logs.rootCauses[]` | Causes racines distinctes (masquées, tronquées à 300 car.), dans l'ordre d'apparition, 20 maximum. |
| `logs.rootCausesTruncated` | `true` si un résumé de cause dépasse 300 caractères ou si plus de 20 causes distinctes ont été trouvées. |
| `responsePreview?`, `responsePreviewTruncated?` | Présents uniquement si l'aperçu de la réponse est non vide. |

```json
{
  "method": "POST",
  "path": "/api/orders",
  "httpStatus": 500,
  "durationMs": 92,
  "log": {"linesRead": 34, "truncated": false},
  "sql": {
    "sqlCount": 4,
    "distinctQueryCount": 2,
    "nPlusOneThreshold": 3,
    "nPlusOneAlerts": [{"sql": "select * from customers where id = ?", "count": 4}],
    "queries": [
      {"sql": "select * from customers where id = ?", "count": 4},
      {"sql": "insert into orders (status) values (?)", "count": 1}
    ]
  },
  "logs": {
    "counts": {"trace": 0, "debug": 2, "info": 28, "warn": 1, "error": 1, "other": 2},
    "count": 2,
    "truncated": false,
    "lineTruncated": false,
    "events": [
      {
        "level": "ERROR",
        "timestamp": "2026-01-15T10:20:30.123Z",
        "logger": "com.example.OrderService",
        "message": "Order creation failed",
        "rootCause": "org.postgresql.util.PSQLException: duplicate key value violates unique constraint"
      }
    ],
    "rootCauses": ["org.postgresql.util.PSQLException: duplicate key value violates unique constraint"]
  },
  "responsePreview": "{\"error\":\"internal\"}",
  "responsePreviewTruncated": false
}
```

### Erreurs spécifiques

Paramètres HTTP communs, erreurs de fichier de log (uniquement si une section dépend des logs ; le snapshot avant
l'appel fait échouer l'outil, une erreur de lecture après l'appel est rapportée dans `log.error`). Pas de
`INVALID_LEVEL_FILTER` ni de `FILTER_TOO_LONG` pour cet outil.

## 8. `inspect_actuator_metrics`

Liste les noms de métriques Micrometer ou détaille une métrique avec filtres de tags via Actuator.

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `metric` | non | Nom exact de métrique (ex. `http.server.requests`), nettoyé des espaces ; omis ou vide = mode liste. Doit respecter `[A-Za-z0-9._-]+` et ≤ 200 caractères, sinon `INVALID_ARGUMENT`. |
| `tagsJson` | non | Objet JSON optionnel `nom → valeur scalaire` (ex. `{"uri":"/api/orders","method":"GET"}`). Exige `metric` (`INVALID_ARGUMENT` sinon). Doit être un objet JSON valide (sinon `INVALID_ARGUMENT`), au plus 20 tags, noms `[A-Za-z0-9._-]+` ≤ 100 caractères, valeurs scalaires ≤ 200 caractères sans caractère de contrôle. |

Les arguments sont validés avant tout appel Actuator. Les tags sont transmis en paramètres `tag=nom:valeur` encodés.

### Réponse

**Mode liste** (`GET /actuator/metrics`) : le payload doit contenir un tableau `names` (sinon
`ACTUATOR_INVALID_RESPONSE`). Les noms sont masqués, tronqués à 200 caractères et triés alphabétiquement.

| Champ | Description |
|---|---|
| `totalCount`, `count` | Nombre total de noms ; nombre renvoyé (≤ 300). |
| `truncated` | `true` si `totalCount > 300`. |
| `names[]` | Noms triés (≤ 300). |

**Mode détail** (`GET /actuator/metrics/{metric}[?tag=nom:valeur…]`) : un HTTP 404 est traduit en `METRIC_NOT_FOUND` ;
un payload non objet donne `ACTUATOR_INVALID_RESPONSE`.

| Champ | Description |
|---|---|
| `name` | Nom de la métrique (masqué, ≤ 200 car. ; à défaut le nom demandé). |
| `description?` | Description masquée et tronquée à 1 000 car. (absente si vide). |
| `baseUnit?` | Unité masquée et tronquée à 100 car. (absente si vide). |
| `tags?` | Présent uniquement si `tagsJson` est fourni : objet des tags effectivement envoyés ; une clé sensible (`SecretMasker.isSensitiveKey`) vaut `***MASKED***`, sinon la valeur est masquée et tronquée à 200 car. |
| `measurements[]` | Jusqu'à 50 mesures : `statistic?` (masqué, ≤ 100 car.), `value?` (nombre recopié ou texte masqué/≤ 200 car.). |
| `availableTags[]` | Jusqu'à 100 tags : `tag?` (masqué, ≤ 100 car.), `values[]` (jusqu'à 200 valeurs, masquées/tronquées à 200 car. ; `***MASKED***` si le nom du tag est sensible). |
| `truncated` | `true` si une des listes `measurements`, `availableTags` ou `values` dépassait son plafond. |

Le mode détail n'inclut pas de champ `count`.

### Erreurs spécifiques

`INVALID_ARGUMENT`, `METRIC_NOT_FOUND`, `ACTUATOR_INVALID_RESPONSE` et erreurs Actuator génériques
(`ACTUATOR_ENDPOINT_NOT_FOUND` pour `/actuator/metrics` non exposé, `ACTUATOR_ACCESS_DENIED`, `TARGET_UNREACHABLE`,
etc.). Les bornes et formats invalides sont contrôlés **avant** tout appel Actuator.

## 9. `inspect_threads`

Inspecte le vidage de threads d'Actuator (`GET /actuator/threaddump`) et détecte les cycles d'attente de verrous.

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `threadFilter` | non | Sous-chaîne insensible à la casse sur le nom du thread (≤ 500 car., sinon `FILTER_TOO_LONG`). |
| `onlyBlocked` | non | `true` pour ne retourner que les threads à l'état `BLOCKED` (`false` par défaut). |
| `maxStackFrames` | non | Nombre maximal de frames de pile par thread : 0–50 (défaut 10) ; hors bornes → `INVALID_ARGUMENT`. |

Le payload doit contenir un tableau `threads` (sinon `ACTUATOR_INVALID_RESPONSE`). Les compteurs par état, le total
`totalThreads` et les cycles de deadlock (`threadId → lockOwnerId`, chaque cycle ramené à une forme canonique) sont
calculés sur **tous** les threads, avant filtrage ou plafonnement. Les états sont normalisés en majuscules ; un thread
sans état vaut `UNKNOWN` et est compté dans `other`. Les noms de threads, verrous, propriétaires et frames sont masqués
puis tronqués à 300 caractères.

### Réponse

| Champ | Description |
|---|---|
| `threadFilter?` | Présent si fourni. |
| `onlyBlocked`, `maxStackFrames` | Valeurs effectives. |
| `totalThreads` | Nombre total de threads du vidage. |
| `counts` | `{runnable, blocked, waiting, timedWaiting, new, terminated, other}` sur tous les threads. |
| `deadlockDetected` | `true` si au moins un cycle est détecté (même au-delà de 20 cycles). |
| `deadlockCycles[]` | Jusqu'à 20 cycles, chacun sous forme de tableau de noms de threads. |
| `matchedCount`, `count` | Threads correspondant aux filtres ; threads renvoyés (≤ 200). |
| `truncated` | `true` si `matchedCount > 200` **ou** si plus de 20 cycles ont été détectés. |
| `threads[]` | Détail : `threadName` (masqué, ≤ 300 car.), `threadId?`, `state` (majuscules, `UNKNOWN` si absent), `lockName?` (≤ 300), `lockOwnerName?` (≤ 300), `lockOwnerId?` (seulement si ≥ 0), `blockedTimeMs?`, `blockedCount?`, `waitedTimeMs?`, `waitedCount?` (issus de `blockedTime`/`waitedTime` numériques d'Actuator), `stackTrace[]` (≤ `maxStackFrames`, chaque frame masquée et ≤ 300 car.), `stackTraceTruncated` (`true` si la pile d'origine dépassait `maxStackFrames`). |

### Erreurs spécifiques

`FILTER_TOO_LONG`, `INVALID_ARGUMENT`, `ACTUATOR_INVALID_RESPONSE`, erreurs Actuator génériques.

## 10. `inspect_loggers`

Liste les loggers d'Actuator (`GET /actuator/loggers`) avec leur niveau configuré et effectif, triés par nom.

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `filter` | non | Sous-chaîne insensible à la casse sur le nom du logger (≤ 500 car., sinon `FILTER_TOO_LONG`). |
| `onlyConfigured` | non | `true` pour ne retourner que les loggers avec un `configuredLevel` explicite (`false` par défaut). |

Le payload doit contenir un objet `loggers` (sinon `ACTUATOR_INVALID_RESPONSE`). L'arbre brut n'est **pas** masqué
globalement (un nom de logger contenant p. ex. `token` masquerait sinon tout son descripteur) ; seuls les noms sont
masqués et tronqués à 300 caractères. Les niveaux sont normalisés en majuscules.

### Réponse

| Champ | Description |
|---|---|
| `filter?` | Présent si fourni. |
| `onlyConfigured` | Valeur effective. |
| `totalCount`, `matchedCount`, `count` | Total des loggers, correspondant aux filtres, renvoyés (≤ 300). |
| `truncated` | `true` si `matchedCount > 300`. |
| `loggers[]` | Champs `name` (masqué, ≤ 300 car.), `configuredLevel` (`null` JSON si hérité/absent), `effectiveLevel` (`null` JSON si absent). |

### Erreurs spécifiques

`FILTER_TOO_LONG`, `ACTUATOR_INVALID_RESPONSE`, erreurs Actuator génériques.

## 11. `diagnose_setup`

Vérifie la configuration SpringLens et la disponibilité des ressources sans rien modifier. Retourne toujours un
diagnostic structuré, même si une ressource est indisponible.

### Paramètres

Aucun.

### Contrôles

| Contrôle | Comportement |
|---|---|
| `target-url`, `actuator-url` | Valident `SPRINGLENS_TARGET_BASE_URL` et `SPRINGLENS_ACTUATOR_BASE_URL` via `LocalhostGuard` (OK/FAIL, code et hint en cas d'échec). |
| `host-policy` | OK si la garde locale est active ; WARN si `SPRINGLENS_ALLOW_NON_LOCALHOST=true`. |
| `oauth2` | OK: reports whether optional OAuth2 browser authentication is disabled or enabled (with authorization/token endpoint URLs, redirect URI and `applyToActuator`). Plaintext `http://` for a remote endpoint fails the check with `OAUTH2_CONFIGURATION_ERROR`. The client secret is never included. |
| `actuator.health` | `GET /actuator/health` : OK si JSON ; HTTP 404 → WARN et poursuite ; `TARGET_UNREACHABLE` ou `ACTUATOR_ACCESS_DENIED` → FAIL et arrêt des sondes d'endpoints ; autre erreur → FAIL. |
| `actuator.<endpoint>` | Pour `beans`, `conditions`, `mappings`, `env`, `flyway`, `loggers`, `metrics` et `threaddump` : OK si JSON ; 404 → WARN avec hint d'exposition ; `ACTUATOR_ACCESS_DENIED`/`TARGET_UNREACHABLE` → FAIL, ajout d'un contrôle `actuator.endpoints` FAIL et arrêt des sondes restantes ; autre erreur → FAIL. |
| `actuator.endpoints` | FAIL si les sondes n'ont pas pu être faites (santé injoignable ou accès refusé, ou arrêt en cours de parcours). |
| `log-file` | Non configuré → WARN (`LOG_FILE_NOT_CONFIGURED`) ; snapshot/lecture/accessibilité en échec → FAIL (`LOG_FILE_*`) ; fichier vide → WARN ; non modifié depuis plus de 15 minutes (`STALE_LOG_AGE`) → WARN ; sinon OK. |
| `db.connection` | `SPRINGLENS_DB_URL` absent → WARN (`DB_NOT_CONFIGURED`) ; sinon `SELECT 1` en lecture seule : OK ou FAIL (et le contrôle suivant n'est pas exécuté). |
| `db.pg_stat_statements` | `SELECT to_regclass('pg_stat_statements') IS NOT NULL` : OK si visible ; sinon WARN avec `PG_STAT_STATEMENTS_UNAVAILABLE` (ou le code de l'erreur JDBC). |

### Réponse

- `status` global : `FAIL` si au moins un contrôle est `FAIL`, sinon `WARN` si au moins un `WARN`, sinon `OK`.
- `summary` : `{ok, warn, fail}`.
- `checks[]` : `{name, status, message, code?, hint?}`. `message` et `hint` sont masqués par `SecretMasker.maskText`.

### Erreurs spécifiques

Aucune erreur métier attendue : les échecs sont rapportés dans les contrôles. Seule une exception inattendue produit
`INTERNAL_ERROR`.

## 12. `inspect_db_activity`

Photographie les sessions PostgreSQL actives ou en transaction ouverte, les requêtes longues et les chaînes de
blocage via deux requêtes fixes en lecture seule sur `pg_stat_activity` et `pg_locks`.

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `minDurationMs` | non | Durée minimale en ms : 0–86 400 000 (défaut 0). Hors bornes → `INVALID_ARGUMENT`. |
| `includeIdleInTransaction` | non | `true` par défaut : inclut les sessions `idle in transaction` / `idle in transaction (aborted)`. |
| `maxRows` | non | Nombre maximal de sessions renvoyées : 1–200 (défaut 50). Hors bornes → `INVALID_ARGUMENT`. |

Les bornes et filtres sont appliqués en Java, jamais concaténés au SQL. La requête d'activité charge uniquement les
`backend_type = 'client backend'` dans les états `active`, `idle in transaction` et `idle in transaction (aborted)`,
hors backend de SpringLens (`pg_backend_pid()`). Les sessions retenues sont triées par `durationMs` décroissant puis
PID croissant. Les arêtes de blocage (`pg_locks` non accordés face au verrou accordé d'une autre session) sont
dédupliquées puis plafonnées à 100.

Le texte SQL est normalisé par `SqlNormalizer` (commentaires supprimés, littéraux remplacés par `?`) puis tronqué à
2 000 caractères ; le placeholder `<insufficient privilege>` est conservé tel quel. Le SQL normalisé n'est **pas**
repasse par `SecretMasker` (masquer après normalisation détruirait les `?`, p. ex. `token = ?` serait pris pour une
paire clé/valeur) : aucune valeur littérale ne peut y figurer. En revanche, les métadonnées (base, utilisateur,
application, adresse client, état, wait events, types et modes de verrou) sont masquées puis tronquées (100 ou 200
caractères selon le champ).

### Réponse

| Champ | Description |
|---|---|
| `filters` | `{minDurationMs, includeIdleInTransaction, maxRows}`. |
| `counts` | `{sessionsLoaded, matched, returned, active, idleInTransaction, blockingEdges}` : lignes chargées avant filtres, sessions retenues/renvoyées, compteurs `active` et `idleInTransaction` parmi les sessions retenues, nombre d'arêtes (dédupliquées). |
| `truncated` | `true` si `matched > maxRows` ou si plus de 100 arêtes de blocage. |
| `blocking` | `{totalCount, truncated, edges[]}` ; `totalCount` = nombre total d'arêtes dédupliquées (avant plafond à 100) ; chaque arête : `blockedPid`, `blockingPid`, `lockType?`, `blockedMode?`, `blockingMode?`, `blockedQuery?`, `blockingQuery?` (SQL normalisé/tronqué). |
| `sessions[]` | `{pid, database?, user?, applicationName?, clientAddr?, state?, waitEventType?, waitEvent?, durationMs, query?}` ; les champs absents sont omis. |

### Erreurs spécifiques

`INVALID_ARGUMENT`, `DB_NOT_CONFIGURED`, `DB_UNREACHABLE`, `DB_ERROR`, erreurs de `LocalhostGuard`.

## 13. `inspect_db_stats`

Statistiques par table (`pg_stat_user_tables`) et par index (`pg_stat_user_indexes` jointe à `pg_index`) via deux
requêtes fixes en lecture seule.

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `tableFilter` | non | Sous-chaîne insensible à la casse sur `schema.table` ou le nom de table (≤ 500 car., sinon `FILTER_TOO_LONG`). Appliqué en Java. |
| `includeUnusedIndexes` | non | `true` par défaut : inclut la liste des index jamais scannés. |

Un index est considéré inutilisé lorsque `idx_scan` est non nul et égal à `0`. Le filtre s'applique aux tables et aux
index (via `schema.table`). `counts.unusedIndexes` compte **tous** les index inutilisés correspondant au filtre, même
si `includeUnusedIndexes=false` ; dans ce cas `unusedIndexes` est un tableau vide et `counts.unusedIndexesReturned=0`.
Les tables sont triées par `schema` puis `table` et plafonnées à 200 ; les index inutilisés sont triés puis plafonnés
à 200 (`unusedIndexesTruncated`, et `truncated` inclut ce dépassement). Les noms (schéma, table, index) sont masqués
et tronqués à 200 caractères.

### Réponse

| Champ | Description |
|---|---|
| `filters` | `{tableFilter?, includeUnusedIndexes}` (`tableFilter` omis si absent). |
| `counts` | `{tablesLoaded, tablesMatched, tablesReturned, unusedIndexes, unusedIndexesReturned}`. |
| `truncated` | `true` si `tablesMatched > 200` **ou** si `unusedIndexesTruncated` est vrai. |
| `unusedIndexesTruncated` | `true` si plus de 200 index inutilisés correspondant au filtre (quand `includeUnusedIndexes=true`). |
| `tables[]` | `schema`, `table`, `seqScans`, `seqTuplesRead`, `indexScans`, `indexTuplesFetched`, `liveTuples`, `deadTuples`, `deadTupleRatio` (arrondi à 4 décimales ; `0.0` si `live + dead <= 0`), `modificationsSinceAnalyze`, `totalBytes`, `tableBytes`, `indexBytes`, `lastVacuum`, `lastAutovacuum`, `lastAnalyze`, `lastAutoanalyze` (instants ISO-8601, ou `null` JSON si absents ; les compteurs absents sont aussi `null` JSON). |
| `unusedIndexes[]` | `schema`, `table`, `index`, `indexScans`, `indexTuplesRead`, `indexTuplesFetched`, `indexBytes`, `unique`, `primary`, `constraintBacked` (`unique || primary`), `droppable` (`!constraintBacked`). |

### Erreurs spécifiques

`FILTER_TOO_LONG`, `DB_NOT_CONFIGURED`, `DB_UNREACHABLE`, `DB_ERROR`, erreurs de `LocalhostGuard`.

## 14. `inspect_top_queries`

Classe les requêtes les plus coûteuses enregistrées par PostgreSQL `pg_stat_statements` (une requête SQL fixe) en
agrégeant en Java par requête normalisée (littéraux remplacés par `?`).

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `orderBy` | non | `totalTime` (défaut) ou `meanTime` (insensible à la casse) ; alias acceptés : `total`, `total_time`, `mean`, `mean_time`. Toute autre valeur → `INVALID_ARGUMENT`. |
| `minCalls` | non | Nombre minimal d'appels : 1–1 000 000 000 (défaut 1). Hors bornes → `INVALID_ARGUMENT`. |
| `limit` | non | Nombre maximal de requêtes renvoyées : 1–100 (défaut 20). Hors bornes → `INVALID_ARGUMENT`. |

Chaque ligne de `pg_stat_statements` (`queryid, query, calls, total_exec_time, mean_exec_time, rows`,
`query IS NOT NULL`) est normalisée puis masquée et tronquée à 2 000 caractères, puis agrégée par texte normalisé
(somme des `calls`, du temps total et des `rows` ; `meanTimeMs = totalTimeMs / calls`). Le tri porte sur le critère
demandé (décroissant), puis sur l'autre temps (décroissant), puis sur le texte de la requête. Les temps sont arrondis
à 3 décimales.

### Réponse

| Champ | Description |
|---|---|
| `orderBy` | `totalTime` ou `meanTime`. |
| `filters` | `{minCalls, limit}`. |
| `rowsLoaded` | Nombre de lignes brutes lues dans `pg_stat_statements`. |
| `distinctQueryCount` | Nombre de requêtes normalisées distinctes (après agrégation, avant `minCalls`). |
| `matchedCount`, `count` | Requêtes retenues après `minCalls` ; renvoyées (≤ `limit`). |
| `truncated` | `true` si `matchedCount > limit` **ou** si `queryTruncated`. |
| `queryTruncated` | `true` si au moins une requête normalisée masquée dépassait 2 000 caractères (flag global). |
| `normalized` | Toujours `true`. |
| `queries[]` | `{query, calls, totalTimeMs, meanTimeMs, rows}`. |

Si l'erreur PostgreSQL est un `DB_ERROR` dont la cause `SQLException` porte le `SQLState` `42P01` (vue absente) ou
`55000` (extension non chargée) — ou, à défaut, dont le message contient `SQLState 42P01`/`SQLState 55000` — elle est
traduite en `PG_STAT_STATEMENTS_UNAVAILABLE` avec un hint d'installation.

### Erreurs spécifiques

`INVALID_ARGUMENT`, `PG_STAT_STATEMENTS_UNAVAILABLE`, `DB_NOT_CONFIGURED`, `DB_UNREACHABLE`, `DB_ERROR`, erreurs de
`LocalhostGuard`.

## 15. `suggest_indexes`

Combine `EXPLAIN` (via `SqlExplainService`) et le snapshot de schéma PostgreSQL (`SchemaSnapshotLoader` exécuté dans
`ReadOnlyJdbcExecutor`) pour proposer des index **indicatifs** sur les colonnes filtrées des `Seq Scan`. Aucune DDL
n'est générée ni exécutée.

### Paramètres

| Nom | Requis | Description |
|---|---|---|
| `sql` | yes | A single `SELECT` or `WITH ... SELECT` (same validation rules as `explain_sql_query`, ≤ 100 000 characters). |
| `analyze` | non | `true` : `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` exécuté dans la transaction lecture seule toujours annulée ; `false`/absent : estimation seule. |

### Déroulé

1. `SqlExplainService.explain(sql, analyze)` (validation, exécution via `ReadOnlyJdbcExecutor`, synthèse) ;
2. chargement du snapshot de schéma (5 requêtes catalogues fixes) ;
3. pour chaque nœud `Seq Scan` ayant `relation` et `filter` non vides : résolution de la table par nom (insensible à la
   casse) ; en cas d'homonymie, `public` est préféré et la relation est signalée comme ambiguë dans `hypotheses` ;
4. extraction des colonnes du schéma dont le nom apparaît comme mot entier dans le filtre (insensible à la casse, ordre
   d'apparition dans le filtre, 4 maximum) ; une suggestion est ignorée si aucune colonne n'est reconnue ou si les
   colonnes de tête sont déjà couvertes par un index valide et non partiel (comparaison insensible à la casse des
   colonnes clés de tête, mono- ou multi-colonnes ; index partiels, expressions et colonnes `INCLUDE` ne comptent
   pas) ;
5. déduplication par `schema + table + colonnes`, plafond de 20 suggestions. `seqScansAnalyzed` compte les scans ayant
   donné lieu à une suggestion potentielle (colonnes reconnues et non couvertes), avant déduplication et plafond.

`planRows` provient de `actualRows` sinon `planRows` (absent si les deux manquent) ; `confidence` vaut `medium` si
`planRows >= 100`, sinon `low` (y compris si `planRows` est absent). Le `reason` est masqué et tronqué à 400
caractères.

### Réponse

| Champ | Description |
|---|---|
| `analyze` | Mode effectif. |
| `sql` | Requête normalisée et masquée. |
| `plan` | Résumé du plan : `analyze?`, `planningTimeMs?`, `executionTimeMs?`, `estimatedCost?`, `estimatedRows?`, `rowsScanned?`, `seqScanCount` (compteur exact, repli sur la taille de `seqScans`), `seqScansTruncated?`, `warnings?`, `warningsTruncated?` (champs présents seulement s'ils existent dans la synthèse). |
| `seqScansAnalyzed` | Nombre de scans filtrés avec colonnes reconnues et non couvertes (avant déduplication/plafond). |
| `suggestionsCount` | Nombre de suggestions renvoyées. |
| `suggestions[]` | `{schema, table, columns[], reason, planRows?, confidence}`. |
| `hypotheses[]` | Quatre hypothèses fixes (portée indicative, aucune DDL, ordre des colonnes issu du filtre, index partiels/expressions/couvrants non proposés) plus, le cas échéant, une hypothèse listant les relations ambiguës résolues heuristiquement. |
| `message` | Présent si aucune suggestion n'a pu être dérivée. |
| `ddlExecuted` | Toujours `false`. |

### Erreurs spécifiques

Validation SQL de `explain_sql_query`, `DB_NOT_CONFIGURED`, `DB_UNREACHABLE`, `DB_ERROR`, `EXPLAIN_NO_RESULT`,
`INVALID_EXPLAIN_OUTPUT`, erreurs de `LocalhostGuard`.

---

## Catalogue des codes d'erreur

Tous les codes sont définis dans `dev.springlens.ErrorCodes`. Le code `MISSING_FK_INDEX` est un **avertissement**
(retourné dans `foreignKeyWarnings`), pas un code d'échec d'outil.

| Domaine | Codes |
|---|---|
| Générique | `INTERNAL_ERROR`, `ERROR` |
| Entrées d'outils | `INVALID_SECTION`, `FILTER_TOO_LONG`, `INVALID_ARGUMENT`, `INVALID_LEVEL_FILTER` |
| Périmètre local / URL | `INVALID_URL`, `NON_LOCALHOST_BLOCKED`, `INVALID_JDBC_URL`, `UNSUPPORTED_DB`, `FORBIDDEN_JDBC_PARAM`, `NON_LOCALHOST_DB_BLOCKED` |
| Appels HTTP cible | `INVALID_HTTP_METHOD`, `METHOD_NOT_ALLOWED`, `INVALID_PATH`, `INVALID_HEADERS`, `TOO_MANY_HEADERS`, `BODY_NOT_ALLOWED`, `BODY_TOO_LARGE` |
| Actuator / loggers | `ACTUATOR_ACCESS_DENIED`, `ACTUATOR_ENDPOINT_NOT_FOUND`, `ACTUATOR_HTTP_ERROR`, `ACTUATOR_INVALID_RESPONSE`, `ACTUATOR_RESPONSE_TOO_LARGE`, `TARGET_UNREACHABLE`, `LOGGER_NOT_FOUND`, `LOGGER_LEVEL_REJECTED`, `INVALID_LOGGER_NAME`, `INVALID_LOG_LEVEL`, `METRIC_NOT_FOUND` |
| Optional OAuth2 | `OAUTH2_CONFIGURATION_ERROR`, `OAUTH2_AUTHORIZATION_FAILED`, `OAUTH2_AUTHORIZATION_TIMEOUT`, `OAUTH2_TOKEN_ERROR` |
| Fichier de log | `LOG_FILE_NOT_CONFIGURED`, `LOG_FILE_NOT_FOUND`, `LOG_FILE_UNREADABLE`, `LOG_READ_FAILED` |
| SQL / PostgreSQL | `EMPTY_SQL`, `SQL_TOO_LONG`, `ONLY_SELECT_ALLOWED`, `MULTI_STATEMENT_NOT_ALLOWED`, `FORBIDDEN_SQL_KEYWORD`, `FORBIDDEN_LOCKING_CLAUSE`, `FORBIDDEN_SQL_FUNCTION`, `INVALID_SQL`, `DB_NOT_CONFIGURED`, `DB_UNREACHABLE`, `DB_ERROR`, `EXPLAIN_NO_RESULT`, `INVALID_EXPLAIN_OUTPUT`, `PG_STAT_STATEMENTS_UNAVAILABLE` |
| Avertissement schéma | `MISSING_FK_INDEX` |
