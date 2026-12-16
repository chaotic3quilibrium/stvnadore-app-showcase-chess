package org.stvnadore.chess.fuzz;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.stvnadore.chess.codec.ChessAstMapper;
import org.stvnadore.chess.codec.ChessBinaryCodec;
import org.stvnadore.chess.domain.BoardState;
import org.stvnadore.chess.domain.GameHistory;
import org.stvnadore.chess.domain.Move;
import org.stvnadore.chess.domain.Piece;
import org.stvnadore.chess.domain.Square;
import org.stvnadore.chess.domain.TurnState;
import org.stvnadore.chess.engine.FenCodec;
import org.stvnadore.chess.engine.MoveValidator;
import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnDiagnostic;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSourceOffsets;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder;
import org.stvnadore.core.binary.StvnBinaryEncoder;
import org.stvnadore.core.binary.StvnSchemaHasher;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentKind;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.validation.MalformedPayloadException;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

public class ChessSerializationFuzzTest {

  private static final String VALID_TURN_1 =
      "( 1 #WHITE ( ( #E 2 ) ( #E 4 ) #None #FALSE 0 ) \"rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR\" 25 )";
  private static final String VALID_TURN_2 =
      "( 2 #BLACK ( ( #E 7 ) ( #E 5 ) #None #FALSE 0 ) \"rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR\" 20 )";

  private static ChessBinaryCodec codec;
  private static String schemaContent;
  private static String defsOnly;

  @BeforeAll
  static void setUp() throws Exception {
    try (InputStream is = ChessSerializationFuzzTest.class.getResourceAsStream("/schemas/chess_turn.gaming.stvn_d")) {
      assertNotNull(is);
      schemaContent = new String(is.readAllBytes(), StandardCharsets.UTF_8);
      codec = new ChessBinaryCodec(schemaContent);
      defsOnly = extractDefsBlockForTest(schemaContent);
    }
  }

  @Test
  @DisplayName("Fuzzing: Continuous randomized legal match simulation across 550+ turns with 100% round-trip equality")
  void testContinuous500TurnLegalMatchSimulation() {
    Random rng = new Random(0xDEADBEEFL);
    List<TurnState> accumulatedTurns = new ArrayList<>(600);
    long turnNumber = 1;

    BoardState currentBoard = BoardState.initial();

    while (accumulatedTurns.size() < 550) {
      List<Move> legalMoves = MoveValidator.generateLegalMoves(currentBoard);
      if (legalMoves.isEmpty() || currentBoard.halfmoveClock() >= 100) {
        currentBoard = BoardState.initial();
        continue;
      }

      Move chosen = legalMoves.get(rng.nextInt(legalMoves.size()));
      BoardState nextBoard = MoveValidator.applyMove(currentBoard, chosen);
      String fen = FenCodec.format(nextBoard);
      int eval = rng.nextInt(2000) - 1000;

      accumulatedTurns.add(new TurnState(turnNumber++, currentBoard.activeColor(), chosen, fen, eval));
      currentBoard = nextBoard;
    }

    assertEquals(550, accumulatedTurns.size());

    GameHistory longGame = new GameHistory(
        "fuzz-match-550-turns",
        "Fuzzer-Alpha",
        "Fuzzer-Beta",
        accumulatedTurns,
        Optional.of(GameHistory.TerminalOutcome.DRAW)
    );

    // 1. Direct Pure-IR Round-trip Verification
    var ast = ChessAstMapper.toStvnAst(longGame, schemaContent);
    GameHistory astDecoded = ChessAstMapper.fromStvnAst(ast);
    assertEquals(longGame, astDecoded, "Pure-IR round-trip must maintain 100% fidelity on 550 turns");

    // 2. Binary Round-trip Verification (Strategy 0x07)
    ByteBuffer buffer = codec.encode(longGame);
    assertNotNull(buffer);
    GameHistory binaryDecoded = codec.decode(buffer);
    assertEquals(longGame, binaryDecoded, "Binary round-trip must maintain 100% fidelity on 550 turns");
  }

  @RepeatedTest(10)
  @DisplayName("Fuzzing: Payload single-bit corruption across binary buffer triggers fail-fast exception")
  void testBitFlipMutationRejection() {
    Random rng = new Random();
    GameHistory game = buildSmallGame();
    ByteBuffer validBuffer = codec.encode(game);
    byte[] validBytes = new byte[validBuffer.remaining()];
    validBuffer.get(validBytes);

    int targetIndex = rng.nextInt(validBytes.length);
    int bitIndex = rng.nextInt(8);
    byte[] corrupted = validBytes.clone();
    corrupted[targetIndex] ^= (byte) (1 << bitIndex);

    Class<? extends Throwable> expectedException = (targetIndex < 4)
        ? IllegalArgumentException.class
        : MalformedPayloadException.class;

    assertThrows(
        expectedException,
        () -> codec.decode(ByteBuffer.wrap(corrupted)),
        "Corrupted byte at index " + targetIndex + " must be rejected with " + expectedException.getSimpleName()
    );
  }

  @Test
  @DisplayName("Sibling Turn Isolation: TurnNumber > 1023 ({ #unsigned #size 10 } :Int) and CentipawnEvaluation > 32767 emit E009 strictly on Turn 3")
  void testTurnNumberAndEvaluationOverflowRejection() {
    assertIsolatedTurn3Fault(
        "( 1024 #WHITE ( ( #G 1 ) ( #F 3 ) #None #FALSE 1 ) \"fen-turn-3\" 30 )",
        "1024",
        "E009",
        "ERR_INTEGER_OVERFLOW"
    );

    assertIsolatedTurn3Fault(
        "( 3 #WHITE ( ( #G 1 ) ( #F 3 ) #None #FALSE 1 ) \"fen-turn-3\" 40000 )",
        "40000",
        "E009",
        "ERR_INTEGER_OVERFLOW"
    );
  }

  @Test
  @DisplayName("Sibling Turn Isolation: Halfmoves > 100 ({ #unsigned #size 7 #maxExcl 101 } :Int) emits E012 strictly on Turn 3")
  void testHalfmovesExceeding100Rejection() {
    assertIsolatedTurn3Fault(
        "( 3 #WHITE ( ( #G 1 ) ( #F 3 ) #None #FALSE 101 ) \"fen-turn-3\" 15 )",
        "101",
        "E012",
        "ERR_CONSTRAINT_VIOLATION"
    );
  }

  @Test
  @DisplayName("Sibling Turn Isolation: Out-of-bounds Rank (0 and 9) emits E012 strictly on Turn 3")
  void testOutOfBoundsCoordinatesRejection() {
    assertIsolatedTurn3Fault(
        "( 3 #WHITE ( ( #G 9 ) ( #F 3 ) #None #FALSE 1 ) \"fen-turn-3\" 15 )",
        "9",
        "E012",
        "ERR_CONSTRAINT_VIOLATION"
    );

    assertIsolatedTurn3Fault(
        "( 3 #WHITE ( ( #G 0 ) ( #F 3 ) #None #FALSE 1 ) \"fen-turn-3\" 15 )",
        "0",
        "E012",
        "ERR_CONSTRAINT_VIOLATION"
    );
  }

  @Test
  @DisplayName("Sibling Turn Isolation: Excluded promotion roles (#KING, #PAWN) emit E012 and unknown color (#SILVER) emits E028 strictly on Turn 3")
  void testInvalidPromotionRoleAndUnknownColorRejection() {
    assertIsolatedTurn3Fault(
        "( 3 #WHITE ( ( #E 7 ) ( #E 8 ) #Some #KING #FALSE 0 ) \"fen-turn-3\" 900 )",
        "#KING",
        "E012",
        "ERR_CONSTRAINT_VIOLATION"
    );

    assertIsolatedTurn3Fault(
        "( 3 #WHITE ( ( #E 7 ) ( #E 8 ) #Some #PAWN #FALSE 0 ) \"fen-turn-3\" 900 )",
        "#PAWN",
        "E012",
        "ERR_CONSTRAINT_VIOLATION"
    );

    assertIsolatedTurn3Fault(
        "( 3 #SILVER ( ( #G 1 ) ( #F 3 ) #None #FALSE 1 ) \"fen-turn-3\" 10 )",
        "#SILVER",
        "E028",
        "ERR_TYPE_MISMATCH"
    );
  }

  @Test
  @DisplayName("Regex Constraint Pinning: Invalid :AlgebraicSquare 'z9' emits E013 / REGEX_MISMATCH on offending literal with sibling isolation")
  void testInvalidAlgebraicSquareRegexRejection() {
    String doc = "{\n  " + defsOnly
        + "\n  :type :Seq( :AlgebraicSquare )\n"
        + "  :body [ \"e2\" \"e4\" \"z9\" ]\n}";

    StvnCompilationResult<StvnDocument> result =
        StvnCompiler.compile(doc, "squares_fault.gaming.stvn", StvnParserConfig.DEFAULT);
    assertTrue(result.hasErrors());
    assertEquals(1, result.diagnostics().size(), () -> "Expected single E013 diagnostic: " + result.diagnostics());

    StvnDiagnostic d = result.diagnostics().getFirst();
    assertEquals(Optional.of("E013"), d.canonicalCode());
    assertEquals(Optional.of("REGEX_MISMATCH"), d.symbolicId());
    int z9Start = doc.indexOf("\"z9\"");
    assertEquals(z9Start, d.startOffset());
    assertEquals(z9Start + 4, d.endOffset());
    assertZeroCompilerJargon(d.message());
  }

  @Test
  @DisplayName("Container Delimiter & Excess Slice Pinning: :Move tuple arity underflow (4 slots) and overflow (7 slots) emit E028 without child/sibling cascade")
  void testMoveTupleArityUnderflowAndOverflowCoordinatePinning() {
    // 1. Underflow: 4-slot :Move (missing HalfmovesSincePawnOrCapture) -> pins strictly to closing ')' of :Move
    String underflowMove = "( ( #G 1 ) ( #F 3 ) #None #FALSE )";
    String underflowTurn3 = "( 3 #WHITE " + underflowMove + " \"fen-turn-3\" 15 )";
    String underflowDoc = buildThreeTurnDocument(underflowTurn3);

    StvnCompilationResult<StvnDocument> underflowRes =
        StvnCompiler.compile(underflowDoc, "move_underflow.gaming.stvn", StvnParserConfig.DEFAULT);
    assertTrue(underflowRes.hasErrors());
    assertEquals(1, underflowRes.diagnostics().size(),
        () -> "Expected exactly 1 diagnostic on 4-slot :Move underflow: " + underflowRes.diagnostics());

    StvnDiagnostic dUnder = underflowRes.diagnostics().getFirst();
    assertEquals(Optional.of("E028"), dUnder.canonicalCode());
    assertEquals(Optional.of("TUPLE_ARITY_MISMATCH"), dUnder.symbolicId());
    int moveStart = underflowDoc.indexOf(underflowMove);
    int moveCloseParen = moveStart + underflowMove.length() - 1;
    assertEquals(moveCloseParen, dUnder.startOffset(), "Underflow must pin strictly to closing ')' delimiter of :Move");
    assertEquals(moveCloseParen + 1, dUnder.endOffset());
    assertZeroCompilerJargon(dUnder.message());

    // 2. Overflow: 7-slot :Move (2 excess elements "999 888") -> pins strictly to excess slice [start("999"), end("888"))
    String overflowMove = "( ( #G 1 ) ( #F 3 ) #None #FALSE 1 999 888 )";
    String overflowTurn3 = "( 3 #WHITE " + overflowMove + " \"fen-turn-3\" 15 )";
    String overflowDoc = buildThreeTurnDocument(overflowTurn3);

    StvnCompilationResult<StvnDocument> overflowRes =
        StvnCompiler.compile(overflowDoc, "move_overflow.gaming.stvn", StvnParserConfig.DEFAULT);
    assertTrue(overflowRes.hasErrors());
    assertEquals(1, overflowRes.diagnostics().size(),
        () -> "Expected exactly 1 diagnostic on 7-slot :Move overflow: " + overflowRes.diagnostics());

    StvnDiagnostic dOver = overflowRes.diagnostics().getFirst();
    assertEquals(Optional.of("E028"), dOver.canonicalCode());
    assertEquals(Optional.of("TUPLE_ARITY_MISMATCH"), dOver.symbolicId());
    int excessStart = overflowDoc.indexOf("999");
    int excessEnd = overflowDoc.indexOf("888") + 3;
    assertEquals(excessStart, dOver.startOffset(), "Overflow must pin strictly to start of first excess element");
    assertEquals(excessEnd, dOver.endOffset(), "Overflow must pin strictly to end of last excess element");
    assertZeroCompilerJargon(dOver.message());
  }

  @Test
  @DisplayName("Universal Unsigned Zero (Positive): 4-radix unsigned zero (0, 0x0, 0b0, 0o0) succeeds on :HalfmovesSincePawnOrCapture and :CentipawnEvaluation with 100% Pure-IR and Strategy 0x07 round-trip fidelity")
  void testUniversalUnsignedZeroAllRadicesAcceptedOnChessClockAndEvaluationFields() {
    String fourTurnUnsignedZeroDoc = "{\n  " + defsOnly
        + "\n  :type :GameHistory\n"
        + "  :body (\n"
        + "    \"uuz-positive-4-radices\" \"Magnus ♟🚀\" \"Hikaru ♞\"\n"
        + "    [\n"
        + "      ( 1 #WHITE ( ( #E 2 ) ( #E 4 ) #None #FALSE 0 ) \"rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR\" 0 )\n"
        + "      ( 2 #BLACK ( ( #E 7 ) ( #E 5 ) #None #FALSE 0x0 ) \"rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR\" 0x0 )\n"
        + "      ( 3 #WHITE ( ( #D 2 ) ( #D 4 ) #None #FALSE 0b0 ) \"rnbqkbnr/pppp1ppp/8/4p3/3PP3/8/PPP2PPP/RNBQKBNR\" 0b0 )\n"
        + "      ( 4 #BLACK ( ( #E 5 ) ( #D 4 ) #None #TRUE 0o0 ) \"rnbqkbnr/pppp1ppp/8/8/3pP3/8/PPP2PPP/RNBQKBNR\" 0o0 )\n"
        + "    ]\n"
        + "    #None\n"
        + "  )\n}";

    StvnCompilationResult<StvnDocument> compiled =
        StvnCompiler.compile(fourTurnUnsignedZeroDoc, "uuz_chess_positive.stvn", StvnParserConfig.STRICT);
    assertTrue(compiled.isSuccess() && !compiled.hasErrors() && !compiled.hasWarnings(),
        () -> "All 4 unsigned zero radices must compile cleanly under STRICT: " + compiled.diagnostics());

    StvnValue rootValue = compiled.document().orElseThrow().payload().orElseThrow();
    GameHistory hydrated = ChessAstMapper.fromStvnAst(rootValue);
    assertEquals(4, hydrated.turns().size());
    for (TurnState turn : hydrated.turns()) {
      assertEquals(0, turn.move().halfmovesSincePawnOrCapture());
      assertEquals(0, turn.evaluationCentipawns());
    }

    ByteBuffer wire = codec.encode(hydrated);
    GameHistory decoded = codec.decode(wire);
    assertEquals(hydrated, decoded);
  }

  @Test
  @DisplayName("Universal Unsigned Zero (E009): Signed minus-zero (-0, -0x0, -0b0, -0o0) on :CentipawnEvaluation, :HalfmovesSincePawnOrCapture, :Rank, and :TurnNumber pins exact USV token span with M == N sibling-turn isolation")
  void testUniversalUnsignedZeroRejectsNegativeZeroAcrossChessFieldsWithAstralOffsetsAndTurnIsolation() {
    List<String> prohibitedZeroTokens = List.of("-0", "-0x0", "-0X0000", "-0b0", "-0B0000", "-0o0", "-0O0000");

    // 1. Signed { #size 16 } :Int (:CentipawnEvaluation) rejects all minus-zero radices on Turn 3
    for (String badZero : prohibitedZeroTokens) {
      assertIsolatedTurn3AstralFault(
          "( 3 #WHITE ( ( #G 1 ) ( #F 3 ) #None #FALSE 1 ) \"fen-turn-3\" " + badZero + " )",
          badZero,
          "E009",
          "ERR_INVALID_NUMERIC_LITERAL"
      );
    }

    // 2. Unsigned { #unsigned #size 7 #maxExcl 101 } :Int (:HalfmovesSincePawnOrCapture) rejects all minus-zero radices on Turn 3
    for (String badZero : List.of("-0", "-0x0", "-0b0", "-0o0")) {
      assertIsolatedTurn3AstralFault(
          "( 3 #WHITE ( ( #G 1 ) ( #F 3 ) #None #FALSE " + badZero + " ) \"fen-turn-3\" 15 )",
          badZero,
          "E009",
          "ERR_INVALID_NUMERIC_LITERAL"
      );
    }

    // 3. E009 takes precedence over #minIncl 1 (E012) on :Rank and :TurnNumber without diagnostic stacking
    assertIsolatedTurn3AstralFault(
        "( 3 #WHITE ( ( #G -0 ) ( #F 3 ) #None #FALSE 1 ) \"fen-turn-3\" 15 )",
        "-0",
        "E009",
        "ERR_INVALID_NUMERIC_LITERAL"
    );
    assertIsolatedTurn3AstralFault(
        "( -0x0 #WHITE ( ( #G 1 ) ( #F 3 ) #None #FALSE 1 ) \"fen-turn-3\" 15 )",
        "-0x0",
        "E009",
        "ERR_INVALID_NUMERIC_LITERAL"
    );
  }

  @Test
  @DisplayName("Universal Unsigned Zero (Telemetry & Pass 2): Implicit :Option(:CentipawnEvaluation), { #ms } :TimeEpoch move clocks, and Pass 2 chess facets/#CONST bindings enforce E009")
  void testUniversalUnsignedZeroOnOptionalEvaluationTimeEpochTelemetryAndPass2ChessConstructs() {
    // 1. Positive { #ms } :TimeEpoch & :SquareIndex 4-radix unsigned zero acceptance
    String validTelemetryDoc = "{\n  " + defsOnly
        + "\n  :type :Tuple( :Seq( :SquareIndex ) :Seq( { #ms } :TimeEpoch ) :Option( :CentipawnEvaluation ) )\n"
        + "  :body ( [ 0 0x0 0b0 0o0 ] [ 0 0x0 0b0 0o0 ] 0x0 )\n}";
    StvnCompilationResult<StvnDocument> validRes =
        StvnCompiler.compile(validTelemetryDoc, "chess_telemetry_valid.stvn", StvnParserConfig.STRICT);
    assertTrue(validRes.isSuccess() && !validRes.hasErrors() && !validRes.hasWarnings(),
        () -> "Unsigned zero across :SquareIndex, :TimeEpoch, and implicit :Option must succeed: " + validRes.diagnostics());

    // 2. Negative Pass 2 facet + nominal #CONST + Pass 3 :TimeEpoch & implicit :Option(:CentipawnEvaluation)
    String invalidTelemetryDoc = "{\n"
        + "  // ♟🚀 Astral chess telemetry USV offset sentinel\n"
        + "  :defs {\n"
        + "    :package :gaming/chess {\n"
        + "      :CentipawnEvaluation { #size 16 } :Int\n"
        + "      :MoveClockEpochMs { #ms } :TimeEpoch\n"
        + "      :BadClockBound { #ms #minIncl -0b0 } :TimeEpoch\n"
        + "      #BAD_DRAW_EVAL :CentipawnEvaluation -0o0\n"
        + "    }\n"
        + "    :use [ :gaming/chess { #strip } ]\n"
        + "  }\n"
        + "  :type :Tuple( :Seq( :MoveClockEpochMs ) :Option( :CentipawnEvaluation ) )\n"
        + "  :body ( [ -0 -0x0 0 ] -0 )\n"
        + "}";

    StvnCompilationResult<StvnDocument> invalidRes =
        StvnCompiler.compile(invalidTelemetryDoc, "chess_telemetry_invalid.stvn", StvnParserConfig.DEFAULT);
    assertTrue(invalidRes.hasErrors());

    List<String> expectedTokens = List.of("-0b0", "-0o0", "-0", "-0x0", "-0");
    assertEquals(expectedTokens.size(), invalidRes.diagnostics().size(),
        () -> "Expected 5 isolated E009 diagnostics with 0 cascades: " + invalidRes.diagnostics());

    StvnSourceOffsets offsets = StvnSourceOffsets.fromSource(invalidTelemetryDoc);
    for (int i = 0; i < expectedTokens.size(); i++) {
      StvnDiagnostic d = invalidRes.diagnostics().get(i);
      assertEquals(Optional.of("E009"), d.canonicalCode());
      assertEquals(Optional.of("ERR_INVALID_NUMERIC_LITERAL"), d.symbolicId());
      assertEquals(expectedTokens.get(i), offsets.substringByCodePoints(d.startOffset(), d.endOffset()));
      assertZeroCompilerJargon(d.message());
    }

    StvnValue.StvnTuple rootTuple = (StvnValue.StvnTuple) invalidRes.document().orElseThrow().payload().orElseThrow();
    StvnValue.StvnSeq clockSeq = (StvnValue.StvnSeq) rootTuple.elements().get(0);
    assertEquals(3, clockSeq.elements().size(), "M == N :Seq cardinality must be preserved via StvnErrorValue");
  }

  @Test
  @DisplayName("IEEE-754 & JSON Prelude Telemetry (Positive): 1-stem .stvn neural/Stockfish WDL, mate/pruned evaluations, browser JSON #NEGATIVE_ZERO, and bit-exact GPU NaN diagnostics compile under STRICT and round-trip 1:1 via Strategy 0x07")
  void testChessEngineAndBrowserJsonPreludeTelemetryStrictCompilationAndStrategy0x07RoundTrip() {
    String telemetryDocSource = String.join("\n",
        "{",
        "  :meta {",
        "    #name \"chess_engine_telemetry\"",
        "    #kind #BODY",
        "  }",
        "  :defs {",
        "    :use [",
        "      :org/stvnadore/prelude { #strip }",
        "      :org/stvnadore/prelude/meta { #strip }",
        "      :org/stvnadore/prelude/ieee754 { #strip }",
        "      :org/stvnadore/prelude/ieee754/bits { #strip }",
        "    ]",
        "    :WdlDistribution :Tuple( :Probability :Probability :Probability )",
        "    :EngineTelemetryEnvelope :Tuple(",
        "      :StvnPosixId64",
        "      :StvnDocumentKind",
        "      :WdlDistribution",
        "      :FiniteFloat32",
        "      :Seq( :Ieee754Float32 )",
        "      :Seq( :JsonRfc8259Float64 )",
        "      :Seq( :Ieee754BitExact32 )",
        "    )",
        "  }",
        "  :type :EngineTelemetryEnvelope",
        "  :body (",
        "    \"opera-game-1858-ply-33\"",
        "    #BODY",
        "    ( 0.985 0.015 0.0 )",
        "    0.9425",
        "    [ 1.25 0.0 #POSITIVE_INFINITY #NEGATIVE_INFINITY #NAN ]",
        "    [ 0.0 -0.375 #NEGATIVE_ZERO 4.5 ]",
        "    [",
        "      0.875",
        "      #NEGATIVE_ZERO",
        "      #POSITIVE_INFINITY",
        "      ( #QUIET_NAN #POSITIVE 0 )",
        "      ( #SIGNALING_NAN #NEGATIVE 1 )",
        "    ]",
        "  )",
        "}"
    );

    StvnCompilationResult<StvnDocument> compiled =
        StvnCompiler.compile(telemetryDocSource, "chess_engine_telemetry.stvn", StvnParserConfig.STRICT);
    assertTrue(compiled.isSuccess() && !compiled.hasErrors() && !compiled.hasWarnings(),
        () -> "4-package Prelude chess telemetry .stvn must compile with 0 errors and 0 warnings under STRICT: "
            + compiled.diagnostics());

    StvnDocument origDoc = compiled.document().orElseThrow();
    StvnSchema rootSchema = origDoc.requireRootType();
    byte[] wireSha256 = StvnSchemaHasher.computeSha256(rootSchema);
    assertEquals(32, wireSha256.length);

    StvnBinaryEncoder encoder = new StvnBinaryEncoder(
        true,
        new SchemaIdentityStrategy.ExplicitSha256(wireSha256),
        true
    );
    ByteBuffer wireBuffer = encoder.encode(origDoc);
    assertEquals((byte) 0x87, wireBuffer.get(4), "Strategy 0x07 + CRC-32C control byte must equal 0x87");

    StvnDocument decodedDoc = StvnBinaryDecoder.decodeDocument(wireBuffer.duplicate(), rootSchema);
    assertEquals(origDoc.payload(), decodedDoc.payload(),
        "Strategy 0x07 binary decode must preserve 1:1 WDL, mate/pruned, JSON #NEGATIVE_ZERO, and bit-exact NaN IR values");
    assertEquals(Optional.of("chess_engine_telemetry"), decodedDoc.requireMeta().name());
    assertEquals(Optional.of(StvnDocumentKind.BODY), decodedDoc.requireMeta().kind());
  }

  @Test
  @DisplayName("IEEE-754 & JSON Prelude Telemetry (Negative): #NAN on :JsonRfc8259Float64 (E012), 0 payload on (#SIGNALING_NAN #POSITIVE 0) (E012), raw -0.0 (E009), and direct-package :use child isolation (E030) fail closed with astral USV pinning")
  void testChessEngineAndBrowserJsonPreludeNegativeCompileTimeBoundaries() {
    // 1. #NAN rejected on browser :JsonRfc8259Float64 with E012 / ERR_CONSTRAINT_VIOLATION and M == N sibling isolation
    String browserJsonNanDoc = String.join("\n",
        "{",
        "  // ♟🚀 Astral chess browser JSON telemetry USV sentinel",
        "  :defs {",
        "    :use [ :org/stvnadore/prelude/ieee754 { #strip } ]",
        "  }",
        "  :type :Seq( :JsonRfc8259Float64 )",
        "  :body [ 0.25 #NEGATIVE_ZERO #NAN ]",
        "}"
    );
    StvnCompilationResult<StvnDocument> jsonNanRes =
        StvnCompiler.compile(browserJsonNanDoc, "browser_json_nan.stvn", StvnParserConfig.DEFAULT);
    assertTrue(jsonNanRes.hasErrors());
    assertEquals(1, jsonNanRes.diagnostics().size(), () -> "Expected single E012: " + jsonNanRes.diagnostics());
    StvnDiagnostic dJsonNan = jsonNanRes.diagnostics().getFirst();
    assertEquals(Optional.of("E012"), dJsonNan.canonicalCode());
    assertEquals(Optional.of("ERR_CONSTRAINT_VIOLATION"), dJsonNan.symbolicId());
    assertEquals("#NAN", StvnSourceOffsets.fromSource(browserJsonNanDoc)
        .substringByCodePoints(dJsonNan.startOffset(), dJsonNan.endOffset()));
    assertZeroCompilerJargon(dJsonNan.message());
    assertEquals(3, ((StvnValue.StvnSeq) jsonNanRes.document().orElseThrow().requirePayload()).elements().size());

    // 2. 0 payload rejected on (#SIGNALING_NAN #POSITIVE 0) inside :Ieee754BitExact32 with E012 / ERR_CONSTRAINT_VIOLATION
    String zeroSnanPayloadDoc = String.join("\n",
        "{",
        "  // ♟🚀 Astral GPU NaN register USV sentinel",
        "  :defs {",
        "    :use [ :org/stvnadore/prelude/ieee754/bits { #strip } ]",
        "  }",
        "  :type :Seq( :Ieee754BitExact32 )",
        "  :body [ ( #QUIET_NAN #POSITIVE 0 ) ( #SIGNALING_NAN #POSITIVE 0 ) ]",
        "}"
    );
    StvnCompilationResult<StvnDocument> snanRes =
        StvnCompiler.compile(zeroSnanPayloadDoc, "gpu_snan_zero.stvn", StvnParserConfig.DEFAULT);
    assertTrue(snanRes.hasErrors());
    assertEquals(1, snanRes.diagnostics().size(), () -> "Expected single E012 on sNaN 0 payload: " + snanRes.diagnostics());
    StvnDiagnostic dSnan = snanRes.diagnostics().getFirst();
    assertEquals(Optional.of("E012"), dSnan.canonicalCode());
    assertEquals(Optional.of("ERR_CONSTRAINT_VIOLATION"), dSnan.symbolicId());
    assertEquals("0", StvnSourceOffsets.fromSource(zeroSnanPayloadDoc)
        .substringByCodePoints(dSnan.startOffset(), dSnan.endOffset()));
    assertTrue(dSnan.message().contains("SignalingNanPayload32"));
    assertZeroCompilerJargon(dSnan.message());
    assertEquals(2, ((StvnValue.StvnSeq) snanRes.document().orElseThrow().requirePayload()).elements().size());

    // 3. Raw -0.0 rejected across :Probability, :JsonRfc8259Float64, and :Ieee754Float32 with E009 / ERR_INVALID_NUMERIC_LITERAL
    String rawNegZeroDoc = String.join("\n",
        "{",
        "  // ♟🚀 Astral minus-zero float USV sentinel",
        "  :defs {",
        "    :use [",
        "      :org/stvnadore/prelude { #strip }",
        "      :org/stvnadore/prelude/ieee754 { #strip }",
        "    ]",
        "  }",
        "  :type :Tuple( :Probability :JsonRfc8259Float64 :Ieee754Float32 )",
        "  :body ( -0.0 -0.0 -0.0 )",
        "}"
    );
    StvnCompilationResult<StvnDocument> negZeroRes =
        StvnCompiler.compile(rawNegZeroDoc, "raw_neg_zero_float.stvn", StvnParserConfig.DEFAULT);
    assertTrue(negZeroRes.hasErrors());
    assertEquals(3, negZeroRes.diagnostics().size(), () -> "Expected 3 isolated E009 diagnostics: " + negZeroRes.diagnostics());
    StvnSourceOffsets negZeroOffsets = StvnSourceOffsets.fromSource(rawNegZeroDoc);
    for (StvnDiagnostic dNeg : negZeroRes.diagnostics()) {
      assertEquals(Optional.of("E009"), dNeg.canonicalCode());
      assertEquals(Optional.of("ERR_INVALID_NUMERIC_LITERAL"), dNeg.symbolicId());
      assertEquals("-0.0", negZeroOffsets.substringByCodePoints(dNeg.startOffset(), dNeg.endOffset()));
      assertZeroCompilerJargon(dNeg.message());
    }

    // 4. Direct-package :use [ :org/stvnadore/prelude/ieee754 { #strip } ] isolates child :Ieee754BitExact32 (E030 / UNDEFINED_TYPE)
    String childPackageIsolationDoc = String.join("\n",
        "{",
        "  // ♟🚀 Astral Guard 1 direct-package :use isolation sentinel",
        "  :defs {",
        "    :use [ :org/stvnadore/prelude/ieee754 { #strip } ]",
        "    :OkVariation :Ieee754Float32",
        "    :IsolatedChildBits :Ieee754BitExact32",
        "  }",
        "  :type :OkVariation",
        "  :body 0.5",
        "}"
    );
    StvnCompilationResult<StvnDocument> isolationRes =
        StvnCompiler.compile(childPackageIsolationDoc, "ieee754_child_isolation.stvn", StvnParserConfig.DEFAULT);
    assertTrue(isolationRes.hasErrors());
    assertEquals(1, isolationRes.diagnostics().size(), () -> "Expected single E030: " + isolationRes.diagnostics());
    StvnDiagnostic dIso = isolationRes.diagnostics().getFirst();
    assertEquals(Optional.of("E030"), dIso.canonicalCode());
    assertEquals(Optional.of("UNDEFINED_TYPE"), dIso.symbolicId());
    assertEquals(":Ieee754BitExact32", StvnSourceOffsets.fromSource(childPackageIsolationDoc)
        .substringByCodePoints(dIso.startOffset(), dIso.endOffset()));
    assertZeroCompilerJargon(dIso.message());
  }

  private static void assertIsolatedTurn3AstralFault(
      String turn3Text,
      String offendingToken,
      String expectedCanonicalCode,
      String expectedSymbolicId
  ) {
    String doc = "{\n  " + defsOnly
        + "\n  :type :GameHistory\n"
        + "  :body (\n"
        + "    \"match-uuz-astral\" \"Paul Morphy ♟🚀\" \"Duke Karl ♜\"\n"
        + "    [\n"
        + "      " + VALID_TURN_1 + "\n"
        + "      " + VALID_TURN_2 + "\n"
        + "      " + turn3Text + "\n"
        + "    ]\n"
        + "    #None\n"
        + "  )\n}";

    StvnCompilationResult<StvnDocument> result =
        StvnCompiler.compile(doc, "match_uuz_fault.stvn", StvnParserConfig.DEFAULT);
    assertTrue(result.hasErrors(), "Expected compilation error for Turn 3 fault: " + turn3Text);
    assertEquals(1, result.diagnostics().size(),
        () -> "M == N sibling isolation violated; expected 1 diagnostic on Turn 3, found: " + result.diagnostics());

    StvnDiagnostic diag = result.diagnostics().getFirst();
    assertEquals(Optional.of(expectedCanonicalCode), diag.canonicalCode());
    assertEquals(Optional.of(expectedSymbolicId), diag.symbolicId());

    StvnSourceOffsets offsets = StvnSourceOffsets.fromSource(doc);
    assertEquals(offendingToken, offsets.substringByCodePoints(diag.startOffset(), diag.endOffset()),
        "Diagnostic USV [startOffset, endOffset) must pin exact offending literal after astral UTF-8 scalars");
    assertZeroCompilerJargon(diag.message());

    StvnValue.StvnTuple rootTuple = (StvnValue.StvnTuple) result.document().orElseThrow().payload().orElseThrow();
    StvnValue.StvnSeq turnsSeq = (StvnValue.StvnSeq) rootTuple.elements().get(3);
    assertEquals(3, turnsSeq.elements().size(), "GameHistory turns :Seq must preserve M == N (3 turns)");
  }

  private static void assertIsolatedTurn3Fault(
      String turn3Text,
      String offendingToken,
      String expectedCanonicalCode,
      String expectedSymbolicId
  ) {
    String doc = buildThreeTurnDocument(turn3Text);
    int turn3Start = doc.indexOf(turn3Text);
    assertTrue(turn3Start > 0);

    StvnCompilationResult<StvnDocument> result =
        StvnCompiler.compile(doc, "match_fault.gaming.stvn", StvnParserConfig.DEFAULT);
    assertTrue(result.hasErrors(), "Expected compilation error for Turn 3 fault: " + turn3Text);
    assertEquals(1, result.diagnostics().size(),
        () -> "M == N sibling isolation violated; expected 1 diagnostic on Turn 3, found: " + result.diagnostics());

    StvnDiagnostic diag = result.diagnostics().getFirst();
    assertEquals(Optional.of(expectedCanonicalCode), diag.canonicalCode());
    assertEquals(Optional.of(expectedSymbolicId), diag.symbolicId());

    int tokenOffsetInTurn3 = doc.indexOf(" " + offendingToken + " ", turn3Start);
    assertTrue(tokenOffsetInTurn3 >= turn3Start, "Offending token must be located inside Turn 3");
    int expectedStart = tokenOffsetInTurn3 + 1;
    int expectedEnd = expectedStart + offendingToken.length();
    assertEquals(expectedStart, diag.startOffset());
    assertEquals(expectedEnd, diag.endOffset());
    assertZeroCompilerJargon(diag.message());
  }

  private static String buildThreeTurnDocument(String turn3Text) {
    return "{\n  " + defsOnly
        + "\n  :type :GameHistory\n"
        + "  :body (\n"
        + "    \"match-sibling-isolation\" \"Paul Morphy\" \"Duke Karl\"\n"
        + "    [\n"
        + "      " + VALID_TURN_1 + "\n"
        + "      " + VALID_TURN_2 + "\n"
        + "      " + turn3Text + "\n"
        + "    ]\n"
        + "    #None\n"
        + "  )\n}";
  }

  private static void assertZeroCompilerJargon(String message) {
    String lower = message.toLowerCase(Locale.ROOT);
    assertFalse(lower.contains("token recognition error"), () -> "Leaked ANTLR jargon: " + message);
    assertFalse(lower.contains("lexernoviablealtexception"), () -> "Leaked ANTLR jargon: " + message);
    assertFalse(lower.contains("no viable alternative"), () -> "Leaked ANTLR jargon: " + message);
    assertFalse(lower.contains("mismatched input"), () -> "Leaked ANTLR jargon: " + message);
  }

  private static GameHistory buildSmallGame() {
    Move m = new Move(Square.fromAlgebraic("e2"), Square.fromAlgebraic("e4"), Optional.empty(), false, 0);
    TurnState turn = new TurnState(1, Piece.PieceColor.WHITE, m, "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1", 20);
    return new GameHistory("small-game", "W", "B", List.of(turn), Optional.empty());
  }

  private static String extractDefsBlockForTest(String schema) {
    int defsIdx = schema.indexOf(StvnVocabulary.KEYWORD_DEFS);
    int openBrace = schema.indexOf('{', defsIdx);
    int depth = 0;
    int closeBrace = -1;
    for (int i = openBrace; i < schema.length(); i++) {
      char c = schema.charAt(i);
      if (c == '{') depth++;
      else if (c == '}') {
        depth--;
        if (depth == 0) {
          closeBrace = i;
          break;
        }
      }
    }
    String defsBlock = schema.substring(defsIdx, closeBrace + 1);
    int lastBrace = defsBlock.lastIndexOf('}');
    return defsBlock.substring(0, lastBrace)
        + "  " + StvnVocabulary.KEYWORD_USE + " [ :gaming/chess { " + StvnVocabulary.FACET_KW_STRIP + " } ]\n  }";
  }
}
