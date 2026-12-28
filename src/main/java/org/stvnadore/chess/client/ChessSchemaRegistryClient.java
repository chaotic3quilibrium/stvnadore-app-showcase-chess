package org.stvnadore.chess.client;

import org.stvnadore.chess.codec.ChessBinaryCodec;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.repository.client.HealthOutcome;
import org.stvnadore.repository.client.PublishOptions;
import org.stvnadore.repository.client.PublishOutcome;
import org.stvnadore.repository.client.RemoteStvnSchemaRegistry;
import org.stvnadore.repository.client.SchemaDetailOutcome;
import org.stvnadore.repository.client.SchemaFetchOutcome;
import org.stvnadore.repository.client.StvnRegistryClientConfig;
import org.stvnadore.repository.client.StvnSchemaRegistryClient;
import org.stvnadore.repository.client.WireLookupHints;
import org.stvnadore.repository.codec.RepoContentNegotiation.WireRepresentation;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/**
 * Tier 1 Pure-STVN domain facade for publishing, inspecting, and resolving the canonical chess
 * domain schema ({@code chess_turn.gaming.stvn_d}) via {@link StvnSchemaRegistryClient} and
 * {@link RemoteStvnSchemaRegistry}.
 * <p>
 * Exchanges Strategy {@code 0x07} ({@code 0x87}) {@code application/stvn-bin; proto=1} and
 * hermetic {@code application/stvn; charset=utf-8} frames exclusively with zero JSON or
 * third-party serializer dependencies, returning total sealed VOP outcomes.
 *
 * @since 2.1.0
 */
public final class ChessSchemaRegistryClient implements AutoCloseable {

  /** Authoritative catalog filename of the canonical chess turn schema ({@code chess_turn.gaming.stvn_d}). */
  public static final String CHESS_TURN_SCHEMA_NAME =
      "chess_turn.gaming" + StvnVocabulary.EXT_STVN_D;

  /** Binary Strategy {@code 0x08} upload filename of the canonical chess turn schema ({@code chess_turn.gaming.stvn_bd}). */
  public static final String CHESS_TURN_BINARY_SCHEMA_NAME =
      "chess_turn.gaming" + StvnVocabulary.EXT_STVN_BD;

  /** Bundled classpath resource path for {@code chess_turn.gaming.stvn_d}. */
  public static final String CHESS_TURN_RESOURCE_PATH =
      "/schemas/" + CHESS_TURN_SCHEMA_NAME;

  /** POSIX domain namespace declared by {@code chess_turn.gaming.stvn_d}. */
  public static final String CHESS_DOMAIN = "gaming";

  /** Fully qualified nominal identifier of the root match history tuple ({@code :gaming/chess/GameHistory}). */
  public static final String GAME_HISTORY_FQNI =
      StvnVocabulary.SIGIL_TYPIC + "gaming/chess/GameHistory";

  /** Frozen 64-character lowercase SHA-256 Document CAS Hash of {@code chess_turn.gaming.stvn_d}. */
  public static final String CHESS_TURN_DOCUMENT_CAS_SHA256 =
      "0610b94e7eaa6b04da9872a6011d4469870ee0e2a1556c06ff75530cacbdbb4d";

  /** Frozen 64-character lowercase Strategy {@code 0x07} SHA-256 wire digest of {@code :gaming/chess/GameHistory}. */
  public static final String GAME_HISTORY_WIRE_SHA256 =
      "2e4b82fdf50c9245ecdbfda202af932dd86c8e1596c929f18c4760aa2698999a";

  private final StvnSchemaRegistryClient delegate;
  private final boolean ownsDelegate;

  /**
   * Constructs a Pure-STVN chess registry client using default {@link StvnRegistryClientConfig}
   * timeouts ({@code 3000 ms} connect, {@code 10000 ms} read) and binary control-plane framing.
   *
   * @param baseUrl registry server base URL (for example {@code "http://127.0.0.1:8080"})
   */
  public ChessSchemaRegistryClient(String baseUrl) {
    this(StvnRegistryClientConfig.of(baseUrl));
  }

  /**
   * Constructs a Pure-STVN chess registry client with an explicit connect and read {@code timeout}.
   *
   * @param baseUrl registry server base URL
   * @param timeout positive connect and read timeout duration
   */
  public ChessSchemaRegistryClient(String baseUrl, Duration timeout) {
    this(StvnRegistryClientConfig.builder(baseUrl)
        .connectTimeout(timeout)
        .readTimeout(timeout)
        .build());
  }

  /**
   * Constructs a Pure-STVN chess registry client from an explicit {@link StvnRegistryClientConfig}.
   *
   * @param config validated Pure-STVN client configuration
   */
  public ChessSchemaRegistryClient(StvnRegistryClientConfig config) {
    this.delegate = new StvnSchemaRegistryClient(config);
    this.ownsDelegate = true;
  }

  /**
   * Wraps a caller-managed {@link StvnSchemaRegistryClient}; calling {@link #close()} leaves
   * {@code delegate} open.
   *
   * @param delegate caller-managed Pure-STVN schema registry client
   */
  public ChessSchemaRegistryClient(StvnSchemaRegistryClient delegate) {
    this.delegate = delegate;
    this.ownsDelegate = false;
  }

  /**
   * Returns the underlying Pure-STVN {@link StvnSchemaRegistryClient}.
   *
   * @return backing {@link StvnSchemaRegistryClient}
   */
  public StvnSchemaRegistryClient delegate() {
    return delegate;
  }

  /**
   * Probes {@code GET /api/v1/health} on the target schema registry.
   *
   * @return total {@link HealthOutcome}
   */
  public HealthOutcome checkHealth() {
    return delegate.checkHealth();
  }

  /**
   * Publishes the bundled {@code chess_turn.gaming.stvn_d} schema while pinning
   * {@code X-STVN-Expected-CAS} to {@link #CHESS_TURN_DOCUMENT_CAS_SHA256}.
   *
   * @return total {@link PublishOutcome}
   */
  public PublishOutcome publishBundledChessSchema() {
    return delegate.publishTextSchema(
        CHESS_TURN_SCHEMA_NAME,
        loadBundledChessSchemaSource(),
        PublishOptions.withExpectedCas(CHESS_TURN_DOCUMENT_CAS_SHA256)
    );
  }

  /**
   * Executes a side-effect-free {@code X-STVN-Dry-Run: true} pre-flight check for the bundled
   * {@code chess_turn.gaming.stvn_d} schema with {@code X-STVN-Expected-CAS} verification.
   *
   * @return total {@link PublishOutcome} ({@link PublishOutcome.DryRunReady} on HTTP {@code 200})
   */
  public PublishOutcome dryRunBundledChessSchema() {
    return delegate.publishTextSchema(
        CHESS_TURN_SCHEMA_NAME,
        loadBundledChessSchemaSource(),
        PublishOptions.dryRun(Optional.of(CHESS_TURN_DOCUMENT_CAS_SHA256), Optional.empty())
    );
  }

  /**
   * Encodes the bundled {@code chess_turn.gaming.stvn_d} schema as a Strategy {@code 0x08}
   * ({@code 0x88}) {@code .stvn_bd} binary frame and publishes it with {@code X-STVN-Expected-CAS}
   * pinned to {@link #CHESS_TURN_DOCUMENT_CAS_SHA256}.
   *
   * @return total {@link PublishOutcome}
   */
  public PublishOutcome publishBundledBinaryChessSchema() {
    ChessBinaryCodec codec = new ChessBinaryCodec(loadBundledChessSchemaSource());
    ByteBuffer bdBuffer = codec.encodeSchemaSelfDescribing();
    byte[] bdBytes = new byte[bdBuffer.remaining()];
    bdBuffer.get(bdBytes);
    return publishBinarySchema(
        CHESS_TURN_BINARY_SCHEMA_NAME,
        bdBytes,
        PublishOptions.withExpectedCas(CHESS_TURN_DOCUMENT_CAS_SHA256)
    );
  }

  /**
   * Publishes a UTF-8 {@code .stvn_d} definitions schema with {@link PublishOptions#DEFAULT}.
   *
   * @param schemaName     target schema filename ({@code <name>.<domain>.stvn_d})
   * @param stvnDefsSource UTF-8 {@code .stvn_d} definitions source text
   * @return total {@link PublishOutcome}
   */
  public PublishOutcome publishSchema(String schemaName, String stvnDefsSource) {
    return delegate.publishTextSchema(schemaName, stvnDefsSource);
  }

  /**
   * Publishes or dry-runs a UTF-8 {@code .stvn_d} definitions schema with explicit {@link PublishOptions}.
   *
   * @param schemaName     target schema filename
   * @param stvnDefsSource UTF-8 {@code .stvn_d} definitions source text
   * @param options        expected CAS, supersession lineage, and dry-run options
   * @return total {@link PublishOutcome}
   */
  public PublishOutcome publishSchema(
      String schemaName,
      String stvnDefsSource,
      PublishOptions options
  ) {
    return delegate.publishTextSchema(schemaName, stvnDefsSource, options);
  }

  /**
   * Publishes a Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd} binary definitions frame
   * with {@link PublishOptions#DEFAULT}.
   *
   * @param schemaName  target schema filename ({@code <name>.<domain>.stvn_bd} or {@code .stvn_d})
   * @param stvnBdBytes Strategy {@code 0x08} binary definitions frame bytes
   * @return total {@link PublishOutcome}
   */
  public PublishOutcome publishBinarySchema(String schemaName, byte[] stvnBdBytes) {
    return delegate.publishBinarySchema(schemaName, stvnBdBytes);
  }

  /**
   * Publishes or dry-runs a Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd} binary definitions
   * frame with explicit {@link PublishOptions}.
   *
   * @param schemaName  target schema filename
   * @param stvnBdBytes Strategy {@code 0x08} binary definitions frame bytes
   * @param options     expected CAS, supersession lineage, and dry-run options
   * @return total {@link PublishOutcome}
   */
  public PublishOutcome publishBinarySchema(
      String schemaName,
      byte[] stvnBdBytes,
      PublishOptions options
  ) {
    return delegate.publishBinarySchema(
        schemaName,
        stvnBdBytes,
        options,
        () -> Thread.currentThread().isInterrupted()
    );
  }

  /**
   * Fetches and cryptographically verifies a UTF-8 {@code .stvn_d} schema by its 64-character
   * SHA-256 Document CAS Hash via {@code GET /api/v1/schemas/cas/{hash}}.
   *
   * @param expectedCasHash 64-character hexadecimal SHA-256 Document CAS Hash
   * @return verified {@link SchemaFetchOutcome}
   */
  public SchemaFetchOutcome fetchByCasHash(String expectedCasHash) {
    return delegate.fetchByCasHash(expectedCasHash);
  }

  /**
   * Fetches and cryptographically verifies a Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd}
   * binary definitions frame by its 64-character SHA-256 Document CAS Hash via {@code GET /api/v1/schemas/cas/{hash}}.
   *
   * @param expectedCasHash 64-character hexadecimal SHA-256 Document CAS Hash
   * @return verified {@link SchemaFetchOutcome}
   */
  public SchemaFetchOutcome fetchBinaryByCasHash(String expectedCasHash) {
    return delegate.fetchBinaryByCasHash(expectedCasHash);
  }

  /**
   * Fetches and cryptographically verifies the canonical {@code chess_turn.gaming.stvn_d} text schema
   * by its frozen Document CAS Hash ({@link #CHESS_TURN_DOCUMENT_CAS_SHA256}).
   *
   * @return verified {@link SchemaFetchOutcome}
   */
  public SchemaFetchOutcome fetchChessSchemaByCasHash() {
    return delegate.fetchByCasHash(CHESS_TURN_DOCUMENT_CAS_SHA256);
  }

  /**
   * Fetches and cryptographically verifies the canonical {@code chess_turn.gaming.stvn_d} Strategy
   * {@code 0x08} ({@code 0x88}) binary frame by its frozen Document CAS Hash ({@link #CHESS_TURN_DOCUMENT_CAS_SHA256}).
   *
   * @return verified {@link SchemaFetchOutcome}
   */
  public SchemaFetchOutcome fetchChessBinarySchemaByCasHash() {
    return delegate.fetchBinaryByCasHash(CHESS_TURN_DOCUMENT_CAS_SHA256);
  }

  /**
   * Fetches and cryptographically verifies a UTF-8 {@code .stvn_d} schema by its catalog filename
   * via {@code GET /api/v1/schemas/{name}/source}.
   *
   * @param schemaName canonical schema filename ({@code <name>.<domain>.stvn_d})
   * @return verified {@link SchemaFetchOutcome}
   */
  public SchemaFetchOutcome fetchSchemaSource(String schemaName) {
    return delegate.fetchSchemaSource(schemaName);
  }

  /**
   * Fetches full schema catalog metadata, reverse supersession lineage, and projected symbol
   * wire digests via {@code GET /api/v1/schemas/{name}}.
   *
   * @param schemaName canonical schema filename ({@code <name>.<domain>.stvn_d})
   * @return total {@link SchemaDetailOutcome}
   */
  public SchemaDetailOutcome fetchSchemaDetail(String schemaName) {
    return delegate.fetchSchemaDetail(schemaName);
  }

  /**
   * Resolves and verifies the owning UTF-8 {@code .stvn_d} schema for a Strategy {@code 0x07}
   * 64-character SHA-256 per-type wire digest via {@code GET /api/v1/schemas/wire-sha256/{typeHash}}.
   *
   * @param typeSha256Hex 64-character hexadecimal wire digest
   * @return verified {@link SchemaFetchOutcome}
   */
  public SchemaFetchOutcome fetchByWireSha256(String typeSha256Hex) {
    return delegate.fetchByWireSha256(typeSha256Hex, WireLookupHints.NONE);
  }

  /**
   * Creates a zero-trust, thread-safe caching {@link RemoteStvnSchemaRegistry} bound to the
   * underlying {@link StvnSchemaRegistryClient} for autonomous cold Strategy {@code 0x06} and
   * Strategy {@code 0x07} binary wire decoding.
   *
   * @return new zero-trust {@link RemoteStvnSchemaRegistry}
   */
  public RemoteStvnSchemaRegistry createRemoteWireRegistry() {
    return new RemoteStvnSchemaRegistry(delegate);
  }

  /**
   * Creates a zero-trust, thread-safe caching {@link RemoteStvnSchemaRegistry} configured with
   * explicit {@link WireLookupHints} and artifact {@link WireRepresentation}.
   *
   * @param hints               optional domain and symbol FQNI disambiguation hints
   * @param fetchRepresentation {@link WireRepresentation#STVN_BINARY} or {@link WireRepresentation#STVN_TEXT}
   * @return new zero-trust {@link RemoteStvnSchemaRegistry}
   */
  public RemoteStvnSchemaRegistry createRemoteWireRegistry(
      WireLookupHints hints,
      WireRepresentation fetchRepresentation
  ) {
    return new RemoteStvnSchemaRegistry(delegate, hints, fetchRepresentation);
  }

  /**
   * Loads the bundled {@code /schemas/chess_turn.gaming.stvn_d} classpath resource as UTF-8 text.
   *
   * @return raw UTF-8 {@code chess_turn.gaming.stvn_d} source text
   */
  public static String loadBundledChessSchemaSource() {
    Optional<InputStream> streamOpt = Optional.ofNullable(
        ChessSchemaRegistryClient.class.getResourceAsStream(CHESS_TURN_RESOURCE_PATH)
    );
    if (streamOpt.isEmpty()) {
      throw new IllegalStateException(
          "Bundled chess schema resource not found on classpath: " + CHESS_TURN_RESOURCE_PATH
      );
    }
    try (InputStream stream = streamOpt.get()) {
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException ioEx) {
      throw new UncheckedIOException(
          "Failed to read bundled chess schema resource: " + CHESS_TURN_RESOURCE_PATH,
          ioEx
      );
    }
  }

  @Override
  public void close() {
    if (ownsDelegate) {
      delegate.close();
    }
  }
}
