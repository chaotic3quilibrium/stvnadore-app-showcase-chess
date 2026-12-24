package org.stvnadore.chess.cli;

import io.javalin.Javalin;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.chess.client.ChessSchemaRegistryClient;
import org.stvnadore.chess.codec.ChessBinaryCodec;
import org.stvnadore.chess.util.SystemErrCapture;
import org.stvnadore.repository.RepositoryApplication;
import org.stvnadore.repository.SimpleSchemaRepositoryEngine;
import org.stvnadore.repository.codec.RepoHttpHeaders;
import org.stvnadore.repository.codec.RepoMediaTypes;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.infrastructure.NoOpRegistryAuthAdapter;
import org.stvnadore.repository.protocol.RegistryMode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ChessCliApplicationTest {

  @Test
  @DisplayName("Valid CLI commands execute successfully with exit code 0")
  void testSuccessfulLifecycleCommands() throws Exception {
    Path tempBinary = Files.createTempFile("chess_sim_", ".stvn_b");
    Path tempPgn = Files.createTempFile("opera_", ".pgn");
    Path tempPgnOutput = Files.createTempFile("opera_out_", ".stvn_b");

    try {
      // 1. Execute simulate -> Exit Code 0
      int simCode = ChessCliApplication.execute(new String[]{"simulate", tempBinary.toString()});
      assertEquals(0, simCode);
      assertTrue(Files.exists(tempBinary));
      assertTrue(Files.size(tempBinary) > 0);

      // 2. Execute verify -> Exit Code 0
      int verifyCode = ChessCliApplication.execute(new String[]{"verify", tempBinary.toString()});
      assertEquals(0, verifyCode);

      // 3. Execute replay (auto mode with delay 0) -> Exit Code 0
      int replayCode = ChessCliApplication.execute(new String[]{"replay", tempBinary.toString(), "--delay", "0", "--ascii"});
      assertEquals(0, replayCode);

      // 4. Execute pgn-import -> Exit Code 0
      String operaPgnContent = """
          [Event "Paris Opera"]
          [White "Paul Morphy"]
          [Black "Duke Karl"]
          [Result "1-0"]

          1. e4 e5 2. Nf3 d6 3. d4 Bg4 4. dxe5 Bxf3 5. Qxf3 dxe5 6. Bc4 Nf6 7. Qb3 Qe7
          8. Nc3 c6 9. Bg5 b5 10. Nxb5 cxb5 11. Bxb5+ Nbd7 12. O-O-O Rd8 13. Rxd7 Rxd7
          14. Rd1 Qe6 15. Bxd7+ Nxd7 16. Qb8+ Nxb8 17. Rd8# 1-0
          """;
      Files.writeString(tempPgn, operaPgnContent);

      int pgnCode = ChessCliApplication.execute(new String[]{"pgn-import", tempPgn.toString(), tempPgnOutput.toString()});
      assertEquals(0, pgnCode);
      assertTrue(Files.exists(tempPgnOutput));
      assertTrue(Files.size(tempPgnOutput) > 0);

      // Verify the generated PGN binary can be replayed
      int replayPgnCode = ChessCliApplication.execute(new String[]{"replay", tempPgnOutput.toString(), "--delay", "0"});
      assertEquals(0, replayPgnCode);

      // 5. Execute poison command -> Exit Code 0 (handled simulation test)
      int poisonCode = ChessCliApplication.execute(new String[]{"poison", tempBinary.toString()});
      assertEquals(0, poisonCode);

      // 6. Execute benchmark command -> Exit Code 0
      int benchCode = ChessCliApplication.execute(new String[]{"benchmark"});
      assertEquals(0, benchCode);

    } finally {
      Files.deleteIfExists(tempBinary);
      Files.deleteIfExists(tempPgn);
      Files.deleteIfExists(tempPgnOutput);
    }
  }

  @Test
  @DisplayName("Unrecognized CLI command emits error to System.err and returns exit code 1")
  void testUnknownCommandRejection() {
    try (SystemErrCapture capture = SystemErrCapture.mute()) {
      int exitCode = ChessCliApplication.execute(new String[]{"unknown_cmd"});
      assertEquals(1, exitCode);
      capture.assertContains("Unknown command: unknown_cmd");
    }
  }

  @Test
  @DisplayName("Verification of non-existent binary file emits error to System.err and returns exit code 1")
  void testMissingFileRejection() {
    try (SystemErrCapture capture = SystemErrCapture.mute()) {
      int exitCode = ChessCliApplication.execute(new String[]{"verify", "non_existent_file.stvn_b"});
      assertEquals(1, exitCode);
      capture.assertContains("File not found:");
      capture.assertContains("Error executing command 'verify':");
    }
  }

  @Test
  @DisplayName("Replaying tampered zero-trust payload emits security alert to System.err and returns exit code 2")
  void testPoisonedPayloadRejection() throws Exception {
    Path tempBinary = Files.createTempFile("poison_source_", ".stvn_b");
    Path tempPoisonFile = Files.createTempFile("poison_target_", ".stvn_b");

    try {
      // Generate a valid binary first
      assertEquals(0, ChessCliApplication.execute(new String[]{"simulate", tempBinary.toString()}));

      // Tamper with header SHA-256 digest
      byte[] validBytes = Files.readAllBytes(tempBinary);
      byte[] poisonedBytes = ChessBinaryCodec.poisonPayload(validBytes);
      Files.write(tempPoisonFile, poisonedBytes);

      try (SystemErrCapture capture = SystemErrCapture.mute()) {
        int exitCode = ChessCliApplication.execute(new String[]{"replay", tempPoisonFile.toString()});
        assertEquals(2, exitCode);
        capture.assertContains("SECURITY ALERT: Poisoned registry payload detected!");
        capture.assertContains("Schema hash mismatch!");
      }
    } finally {
      Files.deleteIfExists(tempBinary);
      Files.deleteIfExists(tempPoisonFile);
    }
  }

  @Test
  @DisplayName("Importing PGN with illegal moves emits engine error to System.err and returns exit code 3")
  void testIllegalPgnMoveRejection() throws Exception {
    Path tempIllegalPgn = Files.createTempFile("illegal_", ".pgn");
    try {
      String illegalPgnContent = """
          [Event "Illegal Move"]
          [White "W"]
          [Black "B"]
          [Result "*"]

          1. e4 e5 2. Ke2 Ke7 3. Ke3 Ke6 4. Kd4 c5+ 5. Kxc5 d5 6. Kb5 Qb6# 7. Ka5 Qxa2 *
          """;
      Files.writeString(tempIllegalPgn, illegalPgnContent);

      try (SystemErrCapture capture = SystemErrCapture.mute()) {
        int exitCode = ChessCliApplication.execute(new String[]{"pgn-import", tempIllegalPgn.toString()});
        assertEquals(3, exitCode);
        capture.assertContains("CHESS ENGINE ERROR: Illegal move:");
      }
    } finally {
      Files.deleteIfExists(tempIllegalPgn);
    }
  }

  @Test
  @DisplayName("CLI publish-schema (--dry-run and live) and cold verify --registry <url> succeed (exit 0) and reject rogue registries (exit 2)")
  void testPublishSchemaAndColdVerifyWithRegistryCliCommands(@TempDir Path tempDir) throws Exception {
    Path casDir = Files.createDirectories(tempDir.resolve("cas"));
    Path binaryOut = tempDir.resolve("cli_match.stvn_b");
    assertEquals(0, ChessCliApplication.execute(new String[]{"simulate", binaryOut.toString()}));

    JdbcDataSource ds = new JdbcDataSource();
    ds.setURL("jdbc:h2:mem:chess_cli_repo_" + UUID.randomUUID().toString().replace("-", "")
        + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
    DatabaseInitializer.initialize(ds, true);

    FileSystemCasStorage casStorage = new FileSystemCasStorage(casDir);
    SimpleSchemaRepositoryEngine engine = new SimpleSchemaRepositoryEngine(
        casStorage,
        new JdbcIndexRepository(ds),
        new ConcurrentHashMapCache(),
        RegistryMode.IMMUTABLE
    );
    Javalin app = RepositoryApplication.createJavalinApp(engine, casStorage, NoOpRegistryAuthAdapter.INSTANCE)
        .start(0);
    String url = "http://127.0.0.1:" + app.port();
    try {
      assertEquals(0, ChessCliApplication.execute(new String[]{"publish-schema", url, "--dry-run"}));
      assertEquals(0, ChessCliApplication.execute(new String[]{"publish-schema", url}));
      assertEquals(0, ChessCliApplication.execute(new String[]{"publish-schema", url}));
      assertEquals(0, ChessCliApplication.execute(new String[]{"verify", binaryOut.toString(), "--registry", url}));
    } finally {
      app.stop();
    }

    // Rogue registry returning tampered schema text for X-STVN-Document-CAS triggers exit code 2 (PoisonedRegistryPayloadException)
    Javalin rogueApp = Javalin.create();
    rogueApp.get("/api/v1/schemas/wire-sha256/{typeHash}", ctx -> {
      ctx.status(200);
      ctx.contentType(RepoMediaTypes.APPLICATION_STVN_UTF8);
      ctx.header(RepoHttpHeaders.X_STVN_DOCUMENT_CAS, ChessSchemaRegistryClient.CHESS_TURN_DOCUMENT_CAS_SHA256);
      ctx.result("{ :meta { #name \"chess_turn\" #domain \"gaming\" #kind #DEFS } :defs { :Fake :Int } }");
    });
    rogueApp.start(0);
    String rogueUrl = "http://127.0.0.1:" + rogueApp.port();
    try (SystemErrCapture capture = SystemErrCapture.mute()) {
      int exitCode = ChessCliApplication.execute(
          new String[]{"verify", binaryOut.toString(), "--registry", rogueUrl}
      );
      assertEquals(2, exitCode);
      capture.assertContains("SECURITY ALERT: Poisoned registry payload detected!");
    } finally {
      rogueApp.stop();
    }
  }
}
