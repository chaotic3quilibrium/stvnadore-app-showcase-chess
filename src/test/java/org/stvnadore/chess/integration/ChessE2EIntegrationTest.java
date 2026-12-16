package org.stvnadore.chess.integration;

import io.javalin.Javalin;
import org.h2.jdbcx.JdbcDataSource;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.chess.bench.ChessWireBenchmarker;
import org.stvnadore.chess.client.ChessSchemaRegistryClient;
import org.stvnadore.chess.client.PublishResultDto;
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
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.edge.SchemaPublishHandler;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@NullMarked
@DisplayName("Real-Repository E2E Integration: Publish .stvn_d & .stvn_bd, 2/64 CAS Fetch, and Strategy 0x07 Opera Game Wire Parity")
public class ChessE2EIntegrationTest {

  private static final String EXPECTED_WIRE_SHA256 =
      "2e4b82fdf50c9245ecdbfda202af932dd86c8e1596c929f18c4760aa2698999a";
  private static final String EXPECTED_REPO_CAS_SHA256 =
      "0610b94e7eaa6b04da9872a6011d4469870ee0e2a1556c06ff75530cacbdbb4d";

  private static String schemaContent = "";

  @TempDir
  Path tempCasDir = Path.of(".");

  private @Nullable JdbcDataSource dataSource;
  private @Nullable Javalin app;
  private String baseUrl = "";

  @BeforeAll
  static void loadCanonicalSchema() throws Exception {
    try (InputStream is = ChessE2EIntegrationTest.class.getResourceAsStream("/schemas/chess_turn.gaming.stvn_d")) {
      assertNotNull(is, "Schema resource /schemas/chess_turn.gaming.stvn_d must exist");
      schemaContent = new String(is.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @BeforeEach
  void startRealRepositoryServer() {
    JdbcDataSource h2DataSource = new JdbcDataSource();
    h2DataSource.setURL("jdbc:h2:mem:chess_e2e_repo_" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
    DatabaseInitializer.initialize(h2DataSource, true);
    this.dataSource = h2DataSource;

    FileSystemCasStorage casStorage = new FileSystemCasStorage(tempCasDir);
    JdbcIndexRepository indexRepository = new JdbcIndexRepository(h2DataSource);
    ConcurrentHashMapCache catalogCache = new ConcurrentHashMapCache();
    SimpleSchemaRepositoryEngine engine = new SimpleSchemaRepositoryEngine(casStorage, indexRepository, catalogCache);
    SchemaPublishHandler handler = new SchemaPublishHandler(engine, casStorage);

    Javalin server = Javalin.create();
    handler.configureRoutes(server);
    server.start(0);
    this.app = server;
    this.baseUrl = "http://localhost:" + server.port();
  }

  @AfterEach
  void stopRealRepositoryServer() {
    if (app != null) {
      app.stop();
    }
  }

  @Test
  @DisplayName("Full E2E Pipeline: Publish chess_turn.gaming.stvn_d to real repository, fetch via 2/64 CAS hash, encode 33-ply Opera Game, and reject poisoned headers")
  void testFullEndToEndPipeline() throws Exception {
    ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(baseUrl);
    ChessBinaryCodec localCodec = new ChessBinaryCodec(schemaContent);
    assertEquals(EXPECTED_WIRE_SHA256, localCodec.getCasHashHex());
    assertEquals(EXPECTED_REPO_CAS_SHA256, localCodec.getRepositoryCasHashHex());

    // 1. Publish .stvn_d Schema to Real Repository Engine
    PublishResultDto publishResult = client.publishSchema("chess_turn.gaming.stvn_d", schemaContent);
    assertNotNull(publishResult);
    assertEquals("chess_turn.gaming.stvn_d", publishResult.schemaName());
    assertEquals("gaming", publishResult.domain());
    assertEquals(localCodec.getRepositoryCasHashHex(), publishResult.casHash());
    assertEquals(0, publishResult.warningsCount());

    Path casShardPath = tempCasDir
        .resolve(publishResult.casHash().substring(0, 2))
        .resolve(publishResult.casHash() + ".stvn_cas.stvn");
    assertTrue(Files.isRegularFile(casShardPath), "2/64 .stvn_cas.stvn shard must exist on disk");

    // 2. Fetch Flattened Canonical Schema by Repository CAS Hash
    String fetchedCanonicalSchema = client.fetchSchemaByCasHash(publishResult.casHash());
    assertNotNull(fetchedCanonicalSchema);

    ChessBinaryCodec remoteCodec = new ChessBinaryCodec(fetchedCanonicalSchema);
    assertEquals(EXPECTED_WIRE_SHA256, remoteCodec.getCasHashHex(),
        "Codec hydrated from repository flattened .stvn_d must compute identical Strategy 0x07 wire SHA-256");

    // 3. Encode and Decode Morphy's 33-Ply 1858 Opera Game Across Local and Remote Codecs
    GameHistory operaGame = ChessWireBenchmarker.getOperaGame();
    assertEquals(33, operaGame.turns().size());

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

  @Test
  @DisplayName("Binary Schema E2E: Encode Strategy 0x08 .stvn_bd, publish to real repository, fetch binary CAS envelope, and round-trip Opera Game")
  void testBinarySchemaPublication() throws Exception {
    ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(baseUrl);
    ChessBinaryCodec localCodec = new ChessBinaryCodec(schemaContent);

    ByteBuffer binBuf = localCodec.encodeSchemaSelfDescribing();
    byte[] binBytes = new byte[binBuf.remaining()];
    binBuf.get(binBytes);
    assertEquals((byte) 0x88, binBytes[4]);

    PublishResultDto result = client.publishBinarySchema("chess_turn.gaming.stvn_bd", binBytes);
    assertNotNull(result);
    assertEquals("chess_turn.gaming.stvn_bd", result.schemaName());
    assertEquals("gaming", result.domain());
    assertEquals(EXPECTED_REPO_CAS_SHA256, result.casHash());
    assertEquals(0, result.warningsCount());

    byte[] fetchedBinSchema = client.fetchBinarySchemaByCasHash(result.casHash());
    var rootPtr = StvnBinaryDecoder.open(ByteBuffer.wrap(fetchedBinSchema));
    String extractedDefsText = StvnBinaryDecoder.extractDefinitionsSource(rootPtr);

    ChessBinaryCodec binHydratedCodec = new ChessBinaryCodec(extractedDefsText);
    assertEquals(EXPECTED_WIRE_SHA256, binHydratedCodec.getCasHashHex());

    GameHistory operaGame = ChessWireBenchmarker.getOperaGame();
    ByteBuffer encodedOpera = binHydratedCodec.encode(operaGame);
    assertEquals(operaGame, localCodec.decode(encodedOpera));
  }

  @Test
  @DisplayName("Prelude Telemetry Schema E2E: Publish companion chess_engine_telemetry.gaming.stvn_d via ChessSchemaRegistryClient, verify 6 non-Prelude H2 symbol rows, and fetch back in both application/stvn and Strategy 0x08 application/stvn-bin (.stvn_bd) formats with 0 errors")
  void testCompanionEngineTelemetryPreludeSchemaPublicationAndDualFormatFetch() throws Exception {
    ChessSchemaRegistryClient client = new ChessSchemaRegistryClient(baseUrl);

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

    PublishResultDto publishResult = client.publishSchema(telemetrySchemaName, telemetrySchemaSource);
    assertNotNull(publishResult);
    assertEquals(telemetrySchemaName, publishResult.schemaName());
    assertEquals("gaming", publishResult.domain());
    assertEquals(0, publishResult.warningsCount());

    String expectedFlattened = StvnSchemaFlattener.flatten(
        Map.of(telemetrySchemaName, telemetrySchemaSource),
        telemetrySchemaName
    );
    String expectedCasHash = HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(expectedFlattened.getBytes(StandardCharsets.UTF_8))
    );
    assertEquals(expectedCasHash, publishResult.casHash());

    Path casShardPath = tempCasDir
        .resolve(publishResult.casHash().substring(0, 2))
        .resolve(publishResult.casHash() + ".stvn_cas.stvn");
    assertTrue(Files.isRegularFile(casShardPath), "2/64 .stvn_cas.stvn shard must exist for telemetry schema");

    // Guard 2: Verify live H2 schema_symbol_catalog persists strictly the 6 user TYPE rows and 0 Prelude symbols
    JdbcDataSource liveDataSource = Objects.requireNonNull(this.dataSource, "H2 dataSource must be initialized");
    Set<String> persistedTypeFqnis = new LinkedHashSet<>();
    try (Connection conn = liveDataSource.getConnection()) {
      try (PreparedStatement ps = conn.prepareStatement(
          "SELECT symbol_fqni, symbol_category FROM schema_symbol_catalog WHERE schema_name = ? ORDER BY symbol_fqni")) {
        ps.setString(1, telemetrySchemaName);
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            String fqni = rs.getString(1);
            String category = rs.getString(2);
            assertEquals("TYPE", category, "Expected TYPE symbol_category for " + fqni);
            assertFalse(fqni.startsWith(":org/stvnadore/prelude") || fqni.startsWith("#org/stvnadore/prelude"),
                "Standard Library Prelude symbol leaked into schema_symbol_catalog: " + fqni);
            persistedTypeFqnis.add(fqni);
          }
        }
      }
      try (PreparedStatement psPrelude = conn.prepareStatement(
          "SELECT COUNT(*) FROM schema_symbol_catalog WHERE symbol_fqni LIKE ':org/stvnadore/prelude%' OR symbol_fqni LIKE '#org/stvnadore/prelude%'");
           ResultSet rsPrelude = psPrelude.executeQuery()) {
        assertTrue(rsPrelude.next());
        assertEquals(0, rsPrelude.getInt(1), "Zero Prelude symbols may exist in schema_symbol_catalog");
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
    String fetchedStvnText = client.fetchSchemaByCasHash(publishResult.casHash());
    StvnCompilationResult<StvnDocument> compiledText =
        StvnCompiler.compile(fetchedStvnText, telemetrySchemaName, StvnParserConfig.STRICT);
    assertTrue(compiledText.isSuccess() && !compiledText.hasErrors() && !compiledText.hasWarnings(),
        () -> "Fetched application/stvn telemetry schema failed STRICT compilation: " + compiledText.diagnostics());
    StvnSchema textTelemetryRoot = compiledText.document().orElseThrow()
        .defs().findType(":ChessEngineTelemetry").orElseThrow();

    // 2. Fetch Strategy 0x08 binary .stvn_bd envelope (Accept: application/stvn-bin) and verify 0 errors & wire digest parity
    byte[] fetchedBdBytes = client.fetchBinarySchemaByCasHash(publishResult.casHash());
    assertTrue(fetchedBdBytes.length > 20);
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
