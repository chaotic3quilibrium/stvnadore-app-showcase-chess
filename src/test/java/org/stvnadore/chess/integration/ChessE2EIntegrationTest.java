package org.stvnadore.chess.integration;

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
import org.stvnadore.chess.client.ChessSchemaRegistryClient;
import org.stvnadore.chess.codec.ChessBinaryCodec;
import org.stvnadore.chess.domain.GameHistory;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnSchemaHasher;
import org.stvnadore.core.binary.exceptions.PoisonedRegistryPayloadException;
import org.stvnadore.core.binary.readers.StvnTupleReader;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.validation.CatalogValidationOutcome;
import org.stvnadore.core.validation.StvnCatalogSchemaValidator;
import org.stvnadore.repository.RepositoryApplication;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.client.PublishOutcome;
import org.stvnadore.repository.client.RemoteStvnSchemaRegistry;
import org.stvnadore.repository.client.SchemaFetchOutcome;
import org.stvnadore.repository.codec.RepoHttpHeaders;
import org.stvnadore.repository.codec.RepoMediaTypes;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.infrastructure.NoOpRegistryAuthAdapter;
import org.stvnadore.repository.protocol.RegistryMode;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@NullMarked
@DisplayName("Real-Repository Pure-STVN E2E Integration: 2/64 CAS, Cold Strategy 0x07 Opera Game Lookup, & Poisoned Registry Defense")
class ChessE2EIntegrationTest {

  private static final String EXPECTED_WIRE_SHA256 =
      ChessSchemaRegistryClient.GAME_HISTORY_WIRE_SHA256;
  private static final String EXPECTED_REPO_CAS_SHA256 =
      ChessSchemaRegistryClient.CHESS_TURN_DOCUMENT_CAS_SHA256;

  private static String schemaContent = "";

  @TempDir
  Path tempCasDir = Path.of(".");

  private JdbcDataSource dataSource = new JdbcDataSource();
  private Javalin app = Javalin.create();
  private String baseUrl = "";

  @BeforeAll
  static void loadCanonicalSchema() {
    schemaContent = ChessSchemaRegistryClient.loadBundledChessSchemaSource();
  }

  @BeforeEach
  void startRealRepositoryServer() {
    JdbcDataSource h2DataSource = new JdbcDataSource();
    h2DataSource.setURL(
        "jdbc:h2:mem:chess_e2e_repo_" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
    );
    DatabaseInitializer.initialize(h2DataSource, true);
    this.dataSource = h2DataSource;

    FileSystemCasStorage casStorage = new FileSystemCasStorage(tempCasDir);
    JdbcIndexRepository indexRepository = new JdbcIndexRepository(h2DataSource);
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
  @DisplayName("US-PUB-15 Cold Strategy 0x07 Proof: Producer publishes chess_turn.gaming.stvn_d (0610b94e...), encodes 33-ply 1858 Opera Game (2e4b82fd...), and cold consumer decodes via /wire-sha256/ and O(1) cache after server shutdown")
  void testAutonomousColdStrategy0x07OperaGameResolutionAndPostShutdownCache() {
    // 1. Producer publishes bundled chess_turn.gaming.stvn_d (201 Created, then 200 IdempotentMatch)
    byte[] operaWireBytes;
    GameHistory expectedOperaGame = ChessWireBenchmarker.getOperaGame();
    assertEquals(33, expectedOperaGame.turns().size());

    try (ChessSchemaRegistryClient producerClient = new ChessSchemaRegistryClient(baseUrl)) {
      PublishOutcome.Created created =
          assertInstanceOf(PublishOutcome.Created.class, producerClient.publishBundledChessSchema());
      assertEquals("chess_turn.gaming.stvn_d", created.entry().schemaName());
      assertEquals(EXPECTED_REPO_CAS_SHA256, created.entry().casHash());
      assertEquals("gaming", created.entry().domain());
      assertEquals(0, created.entry().warningsCount());

      assertInstanceOf(PublishOutcome.IdempotentMatch.class, producerClient.publishBundledChessSchema());

      ChessBinaryCodec producerCodec = new ChessBinaryCodec(schemaContent);
      ByteBuffer encodedBuf = producerCodec.encode(expectedOperaGame);
      operaWireBytes = new byte[encodedBuf.remaining()];
      encodedBuf.get(operaWireBytes);
    }

    // Verify Strategy 0x07 (0x87) header layout: Bytes [0..4) == "STVN", Byte 4 == 0x87, Byte 5 == 0x00, Bytes [6..38) == 2e4b82fd...
    assertEquals(2995, operaWireBytes.length, "33-ply 1858 Opera Game Strategy 0x07 frame must measure 2,995 bytes");
    assertEquals((byte) 0x87, operaWireBytes[4]);
    assertEquals((byte) 0x00, operaWireBytes[5]);
    String embeddedWireDigestHex = HexFormat.of().formatHex(Arrays.copyOfRange(operaWireBytes, 6, 38));
    assertEquals(EXPECTED_WIRE_SHA256, embeddedWireDigestHex);

    // 2. Cold consumer holds ZERO local schema files and ZERO Document CAS strings — only the registry URL and raw .stvn_b bytes
    try (ChessSchemaRegistryClient coldClient = new ChessSchemaRegistryClient(baseUrl)) {
      RemoteStvnSchemaRegistry remoteRegistry = coldClient.createRemoteWireRegistry();
      assertEquals(0, remoteRegistry.cachedTypeCount(), "Cold RemoteStvnSchemaRegistry must start with 0 cached types");

      GameHistory coldDecoded = ChessBinaryCodec.decode(operaWireBytes, remoteRegistry);
      assertEquals(expectedOperaGame, coldDecoded, "Cold Strategy 0x07 decode must reconstruct all 33 Opera Game plies 1:1");
      assertEquals(26, remoteRegistry.cachedTypeCount(), "Resolved chess_turn.gaming.stvn_d must index all 26 nominal :Type digests");

      // Zero-copy flyweight tuple reader also resolves cleanly via RemoteStvnSchemaRegistry
      StvnTupleReader flyweightReader =
          ChessBinaryCodec.openRootTuple(ByteBuffer.wrap(operaWireBytes), remoteRegistry);
      assertEquals(5, flyweightReader.size());
      assertEquals("opera-game-1858", flyweightReader.getString(0));
      assertEquals("Paul Morphy", flyweightReader.getString(1));
      assertEquals("Duke Karl & Count Isouard", flyweightReader.getString(2));

      // 3. Stop the Javalin server completely and verify subsequent decode succeeds from O(1) verified cache
      app.stop();

      GameHistory cachedDecodedAfterShutdown = ChessBinaryCodec.decode(operaWireBytes, remoteRegistry);
      assertEquals(expectedOperaGame, cachedDecodedAfterShutdown,
          "Subsequent Strategy 0x07 decode must succeed from O(1) verified cache with Javalin stopped");
    }
  }

  @Test
  @DisplayName("US-PUB-15 Zero-Trust Rogue Registry Defense: Both tampered CAS bytes and valid-CAS mismatched :Type wire digests fail closed with PoisonedRegistryPayloadException")
  void testColdStrategy0x07FailsClosedWithPoisonedRegistryPayloadExceptionOnRogueRegistry() {
    ChessBinaryCodec producerCodec = new ChessBinaryCodec(schemaContent);
    ByteBuffer encodedBuf = producerCodec.encode(ChessWireBenchmarker.getOperaGame());
    byte[] operaWireBytes = new byte[encodedBuf.remaining()];
    encodedBuf.get(operaWireBytes);

    // Rogue Schema Variant: syntactically valid .stvn_d with valid CAS preimage, but :CentipawnEvaluation widened 16 -> 32 bits
    String substitutedValidSchema = schemaContent.replace(
        ":CentipawnEvaluation { #size 16 } :Int",
        ":CentipawnEvaluation { #size 32 } :Int"
    );
    CatalogValidationOutcome.Valid validSubstituted = assertInstanceOf(
        CatalogValidationOutcome.Valid.class,
        StvnCatalogSchemaValidator.validateForRepository(substitutedValidSchema, "chess_turn.gaming.stvn_d")
    );
    String substitutedCasHash = validSubstituted.casHash();
    assertFalse(EXPECTED_REPO_CAS_SHA256.equals(substitutedCasHash));

    // Attack A: Rogue endpoint serves mutated .stvn_d text while claiming X-STVN-Document-CAS == 0610b94e...
    Javalin rogueTamperedCasServer = Javalin.create();
    rogueTamperedCasServer.get("/api/v1/schemas/wire-sha256/{typeHash}", ctx -> {
      ctx.status(200);
      ctx.contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
      ctx.header(RepoHttpHeaders.X_STVN_DOCUMENT_CAS, EXPECTED_REPO_CAS_SHA256);
      ctx.header(RepoHttpHeaders.X_STVN_SYMBOL_FQNI, ChessSchemaRegistryClient.GAME_HISTORY_FQNI);
      ctx.result(substitutedValidSchema);
    });
    rogueTamperedCasServer.start(0);
    try (ChessSchemaRegistryClient clientA =
             new ChessSchemaRegistryClient("http://127.0.0.1:" + rogueTamperedCasServer.port())) {
      RemoteStvnSchemaRegistry rogueRegistryA = clientA.createRemoteWireRegistry();
      assertThrows(
          PoisonedRegistryPayloadException.class,
          () -> ChessBinaryCodec.decode(operaWireBytes, rogueRegistryA)
      );
      assertEquals(0, rogueRegistryA.cachedTypeCount(), "Tampered CAS response must never populate verified cache");
    } finally {
      rogueTamperedCasServer.stop();
    }

    // Attack B: Rogue endpoint serves a valid schema with its genuine matching X-STVN-Document-CAS,
    // whose :gaming/chess/GameHistory wire SHA-256 does NOT match the requested 2e4b82fd... digest!
    Javalin rogueSubstitutedTypeServer = Javalin.create();
    rogueSubstitutedTypeServer.get("/api/v1/schemas/wire-sha256/{typeHash}", ctx -> {
      ctx.status(200);
      ctx.contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
      ctx.header(RepoHttpHeaders.X_STVN_DOCUMENT_CAS, substitutedCasHash);
      ctx.header(RepoHttpHeaders.X_STVN_SYMBOL_FQNI, ChessSchemaRegistryClient.GAME_HISTORY_FQNI);
      ctx.result(substitutedValidSchema);
    });
    rogueSubstitutedTypeServer.start(0);
    try (ChessSchemaRegistryClient clientB =
             new ChessSchemaRegistryClient("http://127.0.0.1:" + rogueSubstitutedTypeServer.port())) {
      RemoteStvnSchemaRegistry rogueRegistryB = clientB.createRemoteWireRegistry();
      assertThrows(
          PoisonedRegistryPayloadException.class,
          () -> ChessBinaryCodec.decode(operaWireBytes, rogueRegistryB)
      );
      assertEquals(0, rogueRegistryB.cachedTypeCount(), "Mismatched wire-digest schema must never populate verified cache");
    } finally {
      rogueSubstitutedTypeServer.stop();
    }
  }

  @Test
  @DisplayName("Full E2E CAS Pipeline: Publish chess_turn.gaming.stvn_d to real repository, fetch via 2/64 CAS hash, encode 33-ply Opera Game, and reject poisoned headers")
  void testFullEndToEndPipeline() {
    try (ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(baseUrl)) {
      ChessBinaryCodec localCodec = new ChessBinaryCodec(schemaContent);
      assertEquals(EXPECTED_WIRE_SHA256, localCodec.getCasHashHex());
      assertEquals(EXPECTED_REPO_CAS_SHA256, localCodec.getRepositoryCasHashHex());

      // 1. Publish .stvn_d Schema to Real Repository Engine
      PublishOutcome.Created created =
          assertInstanceOf(PublishOutcome.Created.class, client.publishBundledChessSchema());
      assertEquals("chess_turn.gaming.stvn_d", created.entry().schemaName());
      assertEquals("gaming", created.entry().domain());
      assertEquals(localCodec.getRepositoryCasHashHex(), created.entry().casHash());
      assertEquals(0, created.entry().warningsCount());

      Path casShardPath = tempCasDir
          .resolve(created.entry().casHash().substring(0, 2))
          .resolve(created.entry().casHash() + ".stvn_cas.stvn");
      assertTrue(Files.isRegularFile(casShardPath), "2/64 .stvn_cas.stvn shard must exist on disk");

      // 2. Fetch Verified Schema by Repository Document CAS Hash
      SchemaFetchOutcome.FoundText fetched =
          assertInstanceOf(SchemaFetchOutcome.FoundText.class, client.fetchByCasHash(created.entry().casHash()));
      ChessBinaryCodec remoteCodec = new ChessBinaryCodec(fetched.stvnDefsSource());
      assertEquals(EXPECTED_WIRE_SHA256, remoteCodec.getCasHashHex(),
          "Codec hydrated from repository .stvn_d must compute identical Strategy 0x07 wire SHA-256");

      // 3. Encode and Decode Morphy's 33-Ply 1858 Opera Game Across Local and Remote Codecs
      GameHistory operaGame = ChessWireBenchmarker.getOperaGame();
      ByteBuffer localEncoded = localCodec.encode(operaGame);
      ByteBuffer remoteEncoded = remoteCodec.encode(operaGame);

      byte[] localBytes = new byte[localEncoded.remaining()];
      localEncoded.duplicate().get(localBytes);
      byte[] remoteBytes = new byte[remoteEncoded.remaining()];
      remoteEncoded.duplicate().get(remoteBytes);
      assertArrayEquals(localBytes, remoteBytes,
          "Strategy 0x07 binary wire frames must be byte-for-byte identical between local and CAS-hydrated codecs");

      assertEquals(operaGame, remoteCodec.decode(localEncoded.duplicate()));
      assertEquals(operaGame, localCodec.decode(remoteEncoded.duplicate()));

      // 4. Zero-Copy Flyweight Inspection Over Remote Codec
      StvnTupleReader rootReader = remoteCodec.openRootTuple(remoteEncoded.duplicate());
      assertEquals(5, rootReader.size());
      assertEquals(operaGame.gameId(), rootReader.getString(0));
      assertEquals(operaGame.whitePlayer(), rootReader.getString(1));
      assertEquals(operaGame.blackPlayer(), rootReader.getString(2));

      // 5. Corrupt Strategy 0x07 Header SHA-256 Digest and Assert Fail-Closed Rejection
      byte[] poisonedBytes = ChessBinaryCodec.poisonPayload(remoteBytes);
      assertThrows(
          PoisonedRegistryPayloadException.class,
          () -> remoteCodec.decode(ByteBuffer.wrap(poisonedBytes))
      );
      assertThrows(
          PoisonedRegistryPayloadException.class,
          () -> remoteCodec.openRootTuple(ByteBuffer.wrap(poisonedBytes))
      );
    }
  }

  @Test
  @DisplayName("Binary Schema E2E: Encode Strategy 0x08 .stvn_bd, publish to real repository, fetch binary CAS envelope, and round-trip Opera Game")
  void testBinarySchemaPublication() {
    try (ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(baseUrl)) {
      ChessBinaryCodec localCodec = new ChessBinaryCodec(schemaContent);

      ByteBuffer binBuf = localCodec.encodeSchemaSelfDescribing();
      byte[] binBytes = new byte[binBuf.remaining()];
      binBuf.get(binBytes);
      assertEquals((byte) 0x88, binBytes[4]);

      PublishOutcome.Created created = assertInstanceOf(
          PublishOutcome.Created.class,
          client.publishBinarySchema("chess_turn.gaming.stvn_bd", binBytes)
      );
      assertEquals("chess_turn.gaming.stvn_d", created.entry().schemaName());
      assertEquals("gaming", created.entry().domain());
      assertEquals(EXPECTED_REPO_CAS_SHA256, created.entry().casHash());
      assertEquals(0, created.entry().warningsCount());

      SchemaFetchOutcome.FoundBinary fetchedBin = assertInstanceOf(
          SchemaFetchOutcome.FoundBinary.class,
          client.fetchBinaryByCasHash(created.entry().casHash())
      );
      var rootPtr = StvnBinaryDecoder.open(ByteBuffer.wrap(fetchedBin.stvnBdBytes()));
      String extractedDefsText = StvnBinaryDecoder.extractDefinitionsSource(rootPtr);

      ChessBinaryCodec binHydratedCodec = new ChessBinaryCodec(extractedDefsText);
      assertEquals(EXPECTED_WIRE_SHA256, binHydratedCodec.getCasHashHex());

      GameHistory operaGame = ChessWireBenchmarker.getOperaGame();
      ByteBuffer encodedOpera = binHydratedCodec.encode(operaGame);
      assertEquals(operaGame, localCodec.decode(encodedOpera));
    }
  }

  @Test
  @DisplayName("Prelude Telemetry Schema E2E: Publish companion chess_engine_telemetry.gaming.stvn_d via Pure-STVN ChessSchemaRegistryClient, verify 6 non-Prelude H2 symbol rows with type_sha256, and fetch back in both application/stvn and Strategy 0x08 application/stvn-bin (.stvn_bd) formats")
  void testCompanionEngineTelemetryPreludeSchemaPublicationAndDualFormatFetch() throws Exception {
    try (ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(baseUrl)) {
      String telemetrySchemaName = "chess_engine_telemetry.gaming.stvn_d";
      String telemetrySchemaSource = String.join("\n",
          "{",
          "  :meta {",
          "    #name \"chess_engine_telemetry\"",
          "    #domain \"gaming\"",
          "    #kind #DEFS",
          "  }",
          "  :defs {",
          "    :use [",
          "      :org/stvnadore/prelude { #strip }",
          "      :org/stvnadore/prelude/meta { #strip }",
          "      :org/stvnadore/prelude/ieee754 { #strip }",
          "      :org/stvnadore/prelude/ieee754/bits { #strip }",
          "    ]",
          "    :WdlTriplet              :Tuple( :Probability :Probability :Probability )",
          "    :NeuralValueEvaluation   :FiniteFloat32",
          "    :StockfishVariationScore :Ieee754Float32",
          "    :BrowserTelemetryDelta   :JsonRfc8259Float64",
          "    :GpuInferenceRegister    :Ieee754BitExact32",
          "    :ChessEngineTelemetry    :Tuple(",
          "      :StvnPosixId64",
          "      :WdlTriplet",
          "      :NeuralValueEvaluation",
          "      :Seq( :StockfishVariationScore )",
          "      :Seq( :BrowserTelemetryDelta )",
          "      :Seq( :GpuInferenceRegister )",
          "    )",
          "  }",
          "}"
      );

      PublishOutcome.Created created = assertInstanceOf(
          PublishOutcome.Created.class,
          client.publishSchema(telemetrySchemaName, telemetrySchemaSource)
      );
      assertEquals(telemetrySchemaName, created.entry().schemaName());
      assertEquals("gaming", created.entry().domain());
      assertEquals(0, created.entry().warningsCount());

      String expectedFlattened = StvnSchemaFlattener.flatten(
          Map.of(telemetrySchemaName, telemetrySchemaSource),
          telemetrySchemaName
      );
      String expectedCasHash = HexFormat.of().formatHex(
          MessageDigest.getInstance("SHA-256").digest(expectedFlattened.getBytes(StandardCharsets.UTF_8))
      );
      assertEquals(expectedCasHash, created.entry().casHash());

      Path casShardPath = tempCasDir
          .resolve(created.entry().casHash().substring(0, 2))
          .resolve(created.entry().casHash() + ".stvn_cas.stvn");
      assertTrue(Files.isRegularFile(casShardPath), "2/64 .stvn_cas.stvn shard must exist for telemetry schema");

      // Verify live H2 schema_symbol_catalog persists strictly the 6 user TYPE rows with non-empty type_sha256 and 0 Prelude/RepoApi symbols
      Set<String> persistedTypeFqnis = new LinkedHashSet<>();
      try (Connection conn = dataSource.getConnection()) {
        try (PreparedStatement ps = conn.prepareStatement(
            "SELECT symbol_fqni, symbol_category, type_sha256 FROM schema_symbol_catalog WHERE schema_name = ? ORDER BY symbol_fqni")) {
          ps.setString(1, telemetrySchemaName);
          try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
              String fqni = rs.getString(1);
              String category = rs.getString(2);
              String typeSha = rs.getString(3);
              assertEquals("TYPE", category, "Expected TYPE symbol_category for " + fqni);
              assertTrue(typeSha != null && typeSha.length() == 64, "Expected 64-hex type_sha256 for " + fqni);
              assertFalse(fqni.startsWith(":org/stvnadore/prelude") || fqni.startsWith("#org/stvnadore/prelude"),
                  "Standard Library Prelude symbol leaked into schema_symbol_catalog: " + fqni);
              assertFalse(fqni.startsWith(":org/stvnadore/repo") || fqni.startsWith("#org/stvnadore/repo"),
                  "Bundled repo_api_v1 symbol leaked into schema_symbol_catalog: " + fqni);
              persistedTypeFqnis.add(fqni);
            }
          }
        }
      }
      assertEquals(
          Set.of(
              ":WdlTriplet",
              ":NeuralValueEvaluation",
              ":StockfishVariationScore",
              ":BrowserTelemetryDelta",
              ":GpuInferenceRegister",
              ":ChessEngineTelemetry"
          ),
          persistedTypeFqnis,
          "schema_symbol_catalog must contain strictly the 6 user-declared telemetry TYPE symbols"
      );

      // 1. Fetch canonical textual schema (Accept: application/stvn) and verify STRICT compilation
      SchemaFetchOutcome.FoundText fetchedText = assertInstanceOf(
          SchemaFetchOutcome.FoundText.class,
          client.fetchByCasHash(created.entry().casHash())
      );
      StvnCompilationResult<StvnDocument> compiledText =
          StvnCompiler.compile(fetchedText.stvnDefsSource(), telemetrySchemaName, StvnParserConfig.STRICT);
      assertTrue(compiledText.isSuccess() && !compiledText.hasErrors() && !compiledText.hasWarnings(),
          () -> "Fetched application/stvn telemetry schema failed STRICT compilation: " + compiledText.diagnostics());
      StvnSchema textTelemetryRoot = compiledText.document().orElseThrow()
          .defs().findType(":ChessEngineTelemetry").orElseThrow();

      // 2. Fetch Strategy 0x08 binary .stvn_bd envelope (Accept: application/stvn-bin; proto=1) and verify wire digest parity
      SchemaFetchOutcome.FoundBinary fetchedBd = assertInstanceOf(
          SchemaFetchOutcome.FoundBinary.class,
          client.fetchBinaryByCasHash(created.entry().casHash())
      );
      byte[] fetchedBdBytes = fetchedBd.stvnBdBytes();
      assertEquals((byte) 0x88, fetchedBdBytes[4], "Negotiated .stvn_bd Byte 4 must equal 0x88 (CRC-32C | Strategy 0x08)");

      var rootPtr = StvnBinaryDecoder.open(ByteBuffer.wrap(fetchedBdBytes));
      assertInstanceOf(SchemaIdentityStrategy.SelfDescribingSchema.class, rootPtr.context().identityStrategy().orElseThrow());

      StvnCompilationResult<StvnDocument> compiledBinary =
          StvnCompiler.compile(fetchedBdBytes, "chess_engine_telemetry.gaming.stvn_bd", StvnParserConfig.STRICT);
      assertTrue(compiledBinary.isSuccess() && !compiledBinary.hasErrors() && !compiledBinary.hasWarnings(),
          () -> "Fetched application/stvn-bin (.stvn_bd) telemetry schema failed STRICT compilation: " + compiledBinary.diagnostics());
      StvnSchema binaryTelemetryRoot = compiledBinary.document().orElseThrow()
          .defs().findType(":ChessEngineTelemetry").orElseThrow();

      assertArrayEquals(StvnSchemaHasher.computeSha256(textTelemetryRoot), StvnSchemaHasher.computeSha256(binaryTelemetryRoot),
          "Root :ChessEngineTelemetry wire SHA-256 must match 1:1 across application/stvn and application/stvn-bin CAS fetches");
    }
  }
}
