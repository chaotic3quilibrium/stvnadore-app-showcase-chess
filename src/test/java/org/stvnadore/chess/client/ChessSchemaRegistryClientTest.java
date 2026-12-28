package org.stvnadore.chess.client;

import io.javalin.Javalin;
import org.h2.jdbcx.JdbcDataSource;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.chess.bench.ChessWireBenchmarker;
import org.stvnadore.chess.codec.ChessBinaryCodec;
import org.stvnadore.core.StvnSourceOffsets;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.core.ir.StvnDocumentMeta;
import org.stvnadore.core.printer.StvnSourceFormatter;
import org.stvnadore.core.stdlib.StvnRepoApi.SymbolRootKind;
import org.stvnadore.repository.RepositoryApplication;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.client.HealthOutcome;
import org.stvnadore.repository.client.PublishOptions;
import org.stvnadore.repository.client.PublishOutcome;
import org.stvnadore.repository.client.SchemaDetailOutcome;
import org.stvnadore.repository.client.SchemaFetchOutcome;
import org.stvnadore.repository.client.StvnRegistryClientConfig;
import org.stvnadore.repository.codec.RepoContentNegotiation.WireRepresentation;
import org.stvnadore.repository.domain.SchemaMetadata;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.infrastructure.NoOpRegistryAuthAdapter;
import org.stvnadore.repository.protocol.AuthMode;
import org.stvnadore.repository.protocol.CompileDiagnostic;
import org.stvnadore.repository.protocol.ConflictKind;
import org.stvnadore.repository.protocol.DiagnosticSpan;
import org.stvnadore.repository.protocol.RegistryMode;
import org.stvnadore.repository.protocol.SymbolCategory;
import org.stvnadore.repository.protocol.SymbolSummary;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@NullMarked
@DisplayName("ChessSchemaRegistryClient Pure-STVN Control-Plane, 2/64 CAS, & USV Diagnostic Pinning Suite")
class ChessSchemaRegistryClientTest {

  private static final String EXPECTED_REPO_CAS_HASH =
      ChessSchemaRegistryClient.CHESS_TURN_DOCUMENT_CAS_SHA256;
  private static final String EXPECTED_WIRE_CAS_HASH =
      ChessSchemaRegistryClient.GAME_HISTORY_WIRE_SHA256;

  private static String schemaContent = "";

  @TempDir
  Path tempCasDir = Path.of(".");

  private JdbcIndexRepository indexRepository = new JdbcIndexRepository(new JdbcDataSource());
  private Javalin app = Javalin.create();
  private String baseUrl = "";

  @BeforeAll
  static void loadCanonicalSchema() {
    schemaContent = ChessSchemaRegistryClient.loadBundledChessSchemaSource();
  }

  @BeforeEach
  void startRealRepositoryServer() {
    JdbcDataSource dataSource = new JdbcDataSource();
    dataSource.setURL(
        "jdbc:h2:mem:chess_client_repo_" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
    );
    DatabaseInitializer.initialize(dataSource, true);

    FileSystemCasStorage casStorage = new FileSystemCasStorage(tempCasDir);
    this.indexRepository = new JdbcIndexRepository(dataSource);
    ConcurrentHashMapCache catalogCache = new ConcurrentHashMapCache();
    SimpleSchemaRepositoryEngine engine = new SimpleSchemaRepositoryEngine(
        casStorage,
        indexRepository,
        catalogCache,
        RegistryMode.IMMUTABLE
    );

    this.app = RepositoryApplication.createJavalinApp(engine, casStorage, NoOpRegistryAuthAdapter.INSTANCE)
        .start(0);
    this.baseUrl = "http://127.0.0.1:" + app.port();
  }

  @AfterEach
  void stopRealRepositoryServer() {
    app.stop();
  }

  @Test
  @DisplayName("Health, Dry-Run, Bundled Publish (X-STVN-Expected-CAS), 2/64 CAS Shard, SchemaDetail (22 Symbols + Wire SHA-256), and NotFound")
  void testHealthDryRunPublishDetailAndCasFetchAgainstPureStvnRepository() {
    try (ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(baseUrl)) {
      // 1. Health check returns Pure-STVN ServerHealth
      HealthOutcome.Healthy healthy = assertInstanceOf(HealthOutcome.Healthy.class, client.checkHealth());
      assertEquals(RegistryMode.IMMUTABLE, healthy.server().registryMode());
      assertEquals(AuthMode.NONE, healthy.server().authMode());
      assertTrue(healthy.server().databaseHealthy());
      assertTrue(healthy.server().casWritable());

      // 2. Dry-run pre-flight reports wouldCreate = true without writing CAS shard
      PublishOutcome.DryRunReady dryRun =
          assertInstanceOf(PublishOutcome.DryRunReady.class, client.dryRunBundledChessSchema());
      assertTrue(dryRun.verdict().wouldCreate());
      assertEquals(EXPECTED_REPO_CAS_HASH, dryRun.verdict().projectedEntry().casHash());
      Path expectedShard = tempCasDir
          .resolve(EXPECTED_REPO_CAS_HASH.substring(0, 2))
          .resolve(EXPECTED_REPO_CAS_HASH + ".stvn_cas.stvn");
      assertFalse(Files.exists(expectedShard), "Dry-run must not materialize physical CAS shard on disk");

      // 3. Live publishBundledChessSchema (201 Created) materializes 2/64 shard; replay returns 200 IdempotentMatch
      PublishOutcome.Created created =
          assertInstanceOf(PublishOutcome.Created.class, client.publishBundledChessSchema());
      assertEquals("chess_turn.gaming.stvn_d", created.entry().schemaName());
      assertEquals(EXPECTED_REPO_CAS_HASH, created.entry().casHash());
      assertEquals("gaming", created.entry().domain());
      assertEquals(0, created.entry().warningsCount());
      assertTrue(Files.isRegularFile(expectedShard), "2/64 CAS shard must exist on disk: " + expectedShard);

      PublishOutcome.IdempotentMatch idempotent =
          assertInstanceOf(PublishOutcome.IdempotentMatch.class, client.publishBundledChessSchema());
      assertEquals(EXPECTED_REPO_CAS_HASH, idempotent.entry().casHash());

      // 4. Tautological W003 variant reports warningsCount == 1 in SchemaCatalogEntry
      String tautologicalVariant = schemaContent
          .replace("#name \"chess_turn\"", "#name \"chess_turn_taut\"")
          .replace(
              ":SquareIndex      { #unsigned #size 6 } :Int",
              ":SquareIndex      { #unsigned #size 6 #maxExcl 64 } :Int"
          );
      PublishOutcome.Created tautCreated = assertInstanceOf(
          PublishOutcome.Created.class,
          client.publishSchema("chess_turn_taut.gaming.stvn_d", tautologicalVariant)
      );
      assertEquals("chess_turn_taut.gaming.stvn_d", tautCreated.entry().schemaName());
      assertEquals(1, tautCreated.entry().warningsCount(), "Tautological W003 schema must report 1 warning");

      // 5. Fetch verified .stvn_d by Document CAS Hash and by schemaName (/source), plus SchemaDetail symbol wire digest check
      SchemaFetchOutcome.FoundText foundByCas =
          assertInstanceOf(SchemaFetchOutcome.FoundText.class, client.fetchChessSchemaByCasHash());
      assertEquals("chess_turn.gaming.stvn_d", foundByCas.schemaName());
      assertEquals(EXPECTED_REPO_CAS_HASH, foundByCas.casHash());
      ChessBinaryCodec hydratedCodec = new ChessBinaryCodec(foundByCas.stvnDefsSource());
      assertEquals(EXPECTED_WIRE_CAS_HASH, hydratedCodec.getCasHashHex());

      SchemaFetchOutcome.FoundText foundByName = assertInstanceOf(
          SchemaFetchOutcome.FoundText.class,
          client.fetchSchemaSource("chess_turn.gaming.stvn_d")
      );
      assertEquals(EXPECTED_REPO_CAS_HASH, foundByName.casHash());

      SchemaDetailOutcome.Found detailFound = assertInstanceOf(
          SchemaDetailOutcome.Found.class,
          client.fetchSchemaDetail("chess_turn.gaming.stvn_d")
      );
      assertEquals(26, detailFound.detail().symbols().size(), "chess_turn.gaming.stvn_d exports 26 nominal :Type symbols");
      SymbolSummary gameHistorySym = detailFound.detail().symbols().stream()
          .filter(s -> s.symbolFqni().equals(":gaming/chess/GameHistory"))
          .findFirst()
          .orElseThrow();
      assertEquals(SymbolCategory.TYPE, gameHistorySym.category());
      assertEquals(SymbolRootKind.TUPLE, gameHistorySym.rootKind());
      assertEquals(Optional.of(EXPECTED_WIRE_CAS_HASH), gameHistorySym.typeSha256());
      assertTrue(gameHistorySym.typeUuidV8().isPresent());

      // 6. Unknown CAS hash returns total SchemaFetchOutcome.NotFound without throwing unchecked exceptions
      String missingCas = "0".repeat(64);
      SchemaFetchOutcome.NotFound notFound =
          assertInstanceOf(SchemaFetchOutcome.NotFound.class, client.fetchByCasHash(missingCas));
      assertEquals(missingCas, notFound.key());
    }
  }

  @Test
  @DisplayName("Multi-line metadataMap formatted chess_turn.gaming.stvn_d converges on identical 2/64 CAS hash (201 Created -> 200 IdempotentMatch)")
  void testPublishMultiLineFormattedChessSchemaIdempotentCasConvergence() {
    try (ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(baseUrl)) {
      String multiLineInput = schemaContent.replace(
          ":Rank             { #unsigned #size 4 #minIncl 1 #maxExcl 9 } :Int",
          String.join("\n",
              ":Rank {",
              "      #unsigned",
              "      #size 4",
              "      #minIncl 1",
              "      #maxExcl 9",
              "    } :Int"
          )
      );
      String formattedMultiLine = StvnSourceFormatter.format(multiLineInput);
      assertTrue(formattedMultiLine.contains("#unsigned\n"));

      PublishOutcome.Created firstPublish = assertInstanceOf(
          PublishOutcome.Created.class,
          client.publishSchema("chess_turn.gaming.stvn_d", formattedMultiLine)
      );
      assertEquals(EXPECTED_REPO_CAS_HASH, firstPublish.entry().casHash());
      assertEquals(0, firstPublish.entry().warningsCount());

      PublishOutcome.IdempotentMatch secondPublish = assertInstanceOf(
          PublishOutcome.IdempotentMatch.class,
          client.publishSchema("chess_turn.gaming.stvn_d", schemaContent)
      );
      assertEquals(EXPECTED_REPO_CAS_HASH, secondPublish.entry().casHash());
    }
  }

  @Test
  @DisplayName("Bundled Strategy 0x08 .stvn_bd binary schema publishes cleanly, normalizes catalog name to chess_turn.gaming.stvn_d, and fetches back as 0x88 frame")
  void testBinarySchemaPublicationAndBinaryCasFetch() {
    try (ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(baseUrl)) {
      PublishOutcome.Created result =
          assertInstanceOf(PublishOutcome.Created.class, client.publishBundledBinaryChessSchema());
      assertEquals("chess_turn.gaming.stvn_d", result.entry().schemaName());
      assertEquals(EXPECTED_REPO_CAS_HASH, result.entry().casHash());
      assertEquals("gaming", result.entry().domain());
      assertEquals(0, result.entry().warningsCount());

      SchemaFetchOutcome.FoundBinary fetchedBin =
          assertInstanceOf(SchemaFetchOutcome.FoundBinary.class, client.fetchChessBinarySchemaByCasHash());
      byte[] bdBytes = fetchedBin.stvnBdBytes();
      assertTrue(bdBytes.length > 10);
      assertEquals((byte) 0x88, bdBytes[4], "Fetched binary CAS schema must use Strategy 0x08 with CRC-32C (0x88)");

      var rootPtr = StvnBinaryDecoder.open(ByteBuffer.wrap(bdBytes));
      StvnDocumentMeta meta = rootPtr.meta().orElseThrow();
      assertEquals(Optional.of(StvnDocumentKind.DEFS), meta.kind());
      assertEquals(Optional.of("chess_turn"), meta.name());
      assertEquals(Optional.of("gaming"), meta.domain());
    }
  }

  @Test
  @DisplayName("HTTP 409 Conflict outcomes distinguish algebraic SchemaConflict (#Right) and AliasConflict (#Left) without string scraping")
  void testHttp409SchemaConflictAndAliasConflictOutcomes() {
    try (ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(baseUrl)) {
      assertInstanceOf(PublishOutcome.Created.class, client.publishBundledChessSchema());

      // 1. 409 SchemaConflict (#Right :SchemaConflictDetail): modified evaluation bit-width under existing chess_turn.gaming.stvn_d
      String widenedSchema = schemaContent.replace(
          ":CentipawnEvaluation { #size 16 } :Int",
          ":CentipawnEvaluation { #size 32 } :Int"
      );
      PublishOutcome.SchemaConflict schemaConflict = assertInstanceOf(
          PublishOutcome.SchemaConflict.class,
          client.publishSchema("chess_turn.gaming.stvn_d", widenedSchema)
      );
      assertEquals(ConflictKind.SCHEMA_CONFLICT, schemaConflict.conflict().conflictKind());
      assertEquals("chess_turn.gaming.stvn_d", schemaConflict.conflict().existingSchemaName());
      assertEquals("gaming", schemaConflict.conflict().existingDomain());
      assertEquals(EXPECTED_REPO_CAS_HASH, schemaConflict.conflict().existingCasHash());
      assertFalse(EXPECTED_REPO_CAS_HASH.equals(schemaConflict.conflict().submittedCasHash()));

      // 2. 409 AliasConflict (#Left :AliasConflictDetail): existing authoritative catalog owner already claims target CAS hash
      String candidateAliasSchema = String.join("\n",
          "{",
          "  :meta {",
          "    #name \"chess_alias_probe\"",
          "    #domain \"gaming\"",
          "    #kind #DEFS",
          "  }",
          "  :defs {",
          "    :PlyCounter { #unsigned #size 10 } :Int",
          "  }",
          "}"
      );
      PublishOutcome.DryRunReady dryAlias = assertInstanceOf(
          PublishOutcome.DryRunReady.class,
          client.publishSchema("chess_alias_probe.gaming.stvn_d", candidateAliasSchema, PublishOptions.dryRunOnly())
      );
      String targetCas = dryAlias.verdict().projectedEntry().casHash();
      indexRepository.save(
          new SchemaMetadata("preclaimed_chess_owner.gaming.stvn_d", "{}", targetCas, "gaming"),
          candidateAliasSchema
      );

      PublishOutcome.AliasConflict aliasConflict = assertInstanceOf(
          PublishOutcome.AliasConflict.class,
          client.publishSchema("chess_alias_probe.gaming.stvn_d", candidateAliasSchema)
      );
      assertEquals("chess_alias_probe.gaming.stvn_d", aliasConflict.conflict().submittedSchemaName());
      assertEquals("preclaimed_chess_owner.gaming.stvn_d", aliasConflict.conflict().existingSchemaName());
      assertEquals(targetCas, aliasConflict.conflict().casHash());
    }
  }

  @Test
  @DisplayName("HTTP 422 ValidationRejected pins exact 0-based USV / byte DiagnosticSpan (#Some) and header/lineage (#None) spans across STVN_BINARY and STVN_TEXT modes")
  void testHttp422StructuredDiagnosticsPinUsvByteAndNoneCoordinatesAcrossWireModes() {
    ChessBinaryCodec codec = new ChessBinaryCodec(schemaContent);
    ByteBuffer gameBuf = codec.encode(ChessWireBenchmarker.getOperaGame());
    byte[] gameFrameBytes = new byte[gameBuf.remaining()];
    gameBuf.get(gameFrameBytes);

    for (WireRepresentation wireMode : WireRepresentation.values()) {
      StvnRegistryClientConfig cfg = StvnRegistryClientConfig.builder(baseUrl)
          .preferredWireMode(wireMode)
          .build();
      try (ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(cfg)) {
        // 1. Binary Strategy 0x07 #BODY frame uploaded to .stvn_bd -> E028 / ERR_UNSUPPORTED_STRATEGY at byte [4, 5)
        PublishOutcome.ValidationRejected strategyRej = assertInstanceOf(
            PublishOutcome.ValidationRejected.class,
            client.publishBinarySchema("chess_turn.gaming.stvn_bd", gameFrameBytes)
        );
        assertEquals(1, strategyRej.diagnostics().size());
        CompileDiagnostic dStrategy = strategyRej.diagnostics().getFirst();
        assertEquals(Optional.of("E028"), dStrategy.canonicalCode());
        assertEquals(Optional.of("ERR_UNSUPPORTED_STRATEGY"), dStrategy.symbolicId());
        assertEquals(Optional.of(new DiagnosticSpan(1, 4, 4, 5)), dStrategy.span());

        // 2. Astral-prefixed #BODY text document uploaded to .stvn_d -> E031 / ERR_DOCUMENT_KIND_MISMATCH pinned to "#kind #BODY"
        String astralBodyText = String.join("\n",
            "{",
            "  // ♟🚀 Astral chess USV offset sentinel",
            "  :meta { #name \"chess_turn\" #domain \"gaming\" #kind #BODY }",
            "  :type :Int",
            "  :body 42",
            "}"
        );
        PublishOutcome.ValidationRejected kindRej = assertInstanceOf(
            PublishOutcome.ValidationRejected.class,
            client.publishSchema("chess_turn.gaming.stvn_d", astralBodyText)
        );
        CompileDiagnostic dKind = kindRej.diagnostics().getFirst();
        assertEquals(Optional.of("E031"), dKind.canonicalCode());
        assertEquals(Optional.of("ERR_DOCUMENT_KIND_MISMATCH"), dKind.symbolicId());
        DiagnosticSpan kindSpan = dKind.span().orElseThrow();
        assertEquals(
            "#kind #BODY",
            StvnSourceOffsets.fromSource(astralBodyText)
                .substringByCodePoints(kindSpan.startOffset(), kindSpan.endOffset())
        );

        // 3. Astral-prefixed 2.0.1 negative-zero (-0.0) #CONST schema -> E009 / ERR_INVALID_NUMERIC_LITERAL pinned to "-0.0"
        String astralNegZeroSchema = String.join("\n",
            "{",
            "  // ♟🚀 Astral negative-zero USV sentinel",
            "  :meta { #name \"chess_neg_zero\" #domain \"gaming\" #kind #DEFS }",
            "  :defs {",
            "    :EvalRatio :Float",
            "    #BAD_ZERO_EVAL :EvalRatio -0.0",
            "  }",
            "}"
        );
        PublishOutcome.ValidationRejected negZeroRej = assertInstanceOf(
            PublishOutcome.ValidationRejected.class,
            client.publishSchema("chess_neg_zero.gaming.stvn_d", astralNegZeroSchema)
        );
        assertEquals(1, negZeroRej.diagnostics().size());
        CompileDiagnostic dNegZero = negZeroRej.diagnostics().getFirst();
        assertEquals(Optional.of("E009"), dNegZero.canonicalCode());
        assertEquals(Optional.of("ERR_INVALID_NUMERIC_LITERAL"), dNegZero.symbolicId());
        DiagnosticSpan negZeroSpan = dNegZero.span().orElseThrow();
        assertEquals(
            "-0.0",
            StvnSourceOffsets.fromSource(astralNegZeroSchema)
                .substringByCodePoints(negZeroSpan.startOffset(), negZeroSpan.endOffset())
        );

        // 4. Unlocated header preimage mismatch (X-STVN-Expected-CAS) & invalid supersedes lineage -> E031 with #None span
        PublishOutcome.ValidationRejected preimageRej = assertInstanceOf(
            PublishOutcome.ValidationRejected.class,
            client.publishSchema(
                "chess_turn.gaming.stvn_d",
                schemaContent,
                PublishOptions.withExpectedCas("0".repeat(64))
            )
        );
        CompileDiagnostic dPreimage = preimageRej.diagnostics().getFirst();
        assertEquals(Optional.of("E031"), dPreimage.canonicalCode());
        assertEquals(Optional.of("ERR_CAS_PREIMAGE_MISMATCH"), dPreimage.symbolicId());
        assertTrue(dPreimage.span().isEmpty(), "Header preimage mismatch must encode unlocated #None span");

        String v2Schema = schemaContent.replace("#name \"chess_turn\"", "#name \"chess_turn_v2\"");
        PublishOutcome.ValidationRejected lineageRej = assertInstanceOf(
            PublishOutcome.ValidationRejected.class,
            client.publishSchema(
                "chess_turn_v2.gaming.stvn_d",
                v2Schema,
                PublishOptions.withSupersedesCas("f".repeat(64))
            )
        );
        CompileDiagnostic dLineage = lineageRej.diagnostics().getFirst();
        assertEquals(Optional.of("E031"), dLineage.canonicalCode());
        assertEquals(Optional.of("ERR_INVALID_SUPERSEDES_LINEAGE"), dLineage.symbolicId());
        assertTrue(dLineage.span().isEmpty(), "Invalid supersedes lineage header must encode unlocated #None span");
      }
    }
  }
}
