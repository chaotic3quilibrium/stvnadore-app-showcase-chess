# STVN Chess Reference Application (`stvnadore-app-showcase-chess`)

[![STVN Chess Reference Application](https://img.shields.io/badge/STVN%20App%20Showcase%20Chess-2.1.0-blue.svg)](https://github.com/chaotic3quilibrium/stvnadore-app-showcase-chess/blob/main/docs/CHESS_DEVELOPER_ADVANTAGES.md)
[![Java 21 LTS](https://img.shields.io/badge/Java-21%20LTS-blue.svg)](https://openjdk.org/projects/jdk/21/)
[![Build Status](https://img.shields.io/badge/build-passing-brightgreen.svg)]()
[![STVN Core](https://img.shields.io/badge/STVN%20Core-2.1.0-orange.svg)](https://github.com/chaotic3quilibrium/stvnadore-core)
[![STVN Repository Client](https://img.shields.io/badge/STVN%20Repository%20Client-2.1.0-teal.svg)](https://github.com/chaotic3quilibrium/stvnadore-repository)
[![Zero-Trust](https://img.shields.io/badge/Zero--Trust-Strategy%200x87%20CRC32C-success.svg)]()

Production reference application demonstrating STVN 2.1.0 pure-IR domain mapping, Pure-STVN schema registry integration (`stvnadore-repository-client`), autonomous Strategy `0x07` cold binary wire decoding (`RemoteStvnSchemaRegistry`), CRC-32C trailer framing, FIDE-compliant chess rule evaluation, wire format efficiency benchmarking, and an interactive terminal visualizer.

---

- Version: 2.1.0 - 2026.12.24

---

**Table of Contents**

<!-- TOC -->
* [STVN Chess Reference Application (`stvnadore-app-showcase-chess`)](#stvn-chess-reference-application-stvnadore-app-showcase-chess)
  * [Architecture Overview](#architecture-overview)
  * [STVN Schema & Bit-Width Design](#stvn-schema--bit-width-design)
    * [Bit-Width Allocation Rationale](#bit-width-allocation-rationale)
  * [Wire Size Benchmarking](#wire-size-benchmarking)
    * [1. Paul Morphy's 1858 Opera Game (33 plies)](#1-paul-morphys-1858-opera-game-33-plies)
    * [2. Kasparov vs Deep Blue 1997 Game 6 (37 plies)](#2-kasparov-vs-deep-blue-1997-game-6-37-plies)
    * [3. Synthetic Randomized Match (100 plies)](#3-synthetic-randomized-match-100-plies)
  * [CLI Command Reference & Usage](#cli-command-reference--usage)
    * [Exit Status Contract](#exit-status-contract)
    * [Subcommand Invocation Examples](#subcommand-invocation-examples)
  * [Zero-Trust Security Model](#zero-trust-security-model)
  * [Interactive Terminal Replay Visualizer](#interactive-terminal-replay-visualizer)
  * [PGN Import & Interoperability](#pgn-import--interoperability)
  * [Build & Test Execution](#build--test-execution)
    * [Prerequisites](#prerequisites)
    * [Build Commands](#build-commands)
* [Support](#support)
  * [License](#license)
    * [GNU AFFERO GENERAL PUBLIC LICENSE](#gnu-affero-general-public-license)
    * [REALLY HATE the GNU AFFERO GENERAL PUBLIC LICENSE, a.k.a. AGPLv3?](#really-hate-the-gnu-affero-general-public-license-aka-agplv3)
    * [FYI, I'd prefer to move stvnadore-app-showcase-chess to an Apache 2.0 license](#fyi-id-prefer-to-move-stvnadore-app-showcase-chess-to-an-apache-20-license)
    * [I'm not looking to win the lottery, I just don't want to work for free](#im-not-looking-to-win-the-lottery-i-just-dont-want-to-work-for-free)
* [Version History](#version-history)
  * [v2.1.0](#v210)
  * [v2.0.1](#v201)
  * [v2.0.0](#v200)
<!-- TOC -->

---

## Architecture Overview

The system is organized into modular layers enforcing a strict separation of concerns across domain modeling, chess rules, pure-IR binary serialization, Pure-STVN schema registry discovery, benchmarking, and interactive CLI presentation:

```mermaid
flowchart TD
    subgraph CLI["CLI Layer (org.stvnadore.chess.cli)"]
        CliApp["ChessCliApplication (POSIX 0, 1, 2, 3 Exit Codes)"]
        Renderer["AsciiBoardRenderer (Unicode and Plain ASCII Grids)"]
    end

    subgraph Engine["Engine Layer (org.stvnadore.chess.engine)"]
        MGen["MoveGenerator"]
        MVal["MoveValidator"]
        TDet["TerminalDetector (Checkmate, Stalemate, 50-Move, Insufficient)"]
        Fen["FenCodec"]
        Pgn["PgnParser (Zero-Dependency SAN Parser)"]
    end

    subgraph Codec["Codec Layer (org.stvnadore.chess.codec)"]
        BinCodec["ChessBinaryCodec (Strategy 0x07 and 0x08 Pure-IR Codec)"]
        AstMapper["ChessAstMapper (Pure-IR StvnMapper Domain Converter)"]
    end

    subgraph Client["Pure-STVN Registry Client Layer (org.stvnadore.chess.client)"]
        ChessReg["ChessSchemaRegistryClient (Zero-Jackson Tier 1 Facade)"]
        SdkClient["StvnSchemaRegistryClient (repo_api_v1 0x87 Binary Control Plane)"]
        RemoteWire["RemoteStvnSchemaRegistry (Cold /wire-sha256/ O(1) Wire Cache)"]
    end

    subgraph Domain["Domain Layer (org.stvnadore.chess.domain)"]
        GH["GameHistory"]
        TS["TurnState"]
        BS["BoardState"]
        MV["Move"]
        SQ["Square"]
        PC["Piece"]
    end

    subgraph Bench["Benchmarking Layer (org.stvnadore.chess.bench)"]
        Benchmarker["ChessWireBenchmarker (Scoped Jackson JSON Wire Comparator)"]
        FlatCodec["FlatBinaryCodec"]
        BenchRes["BenchmarkResult"]
    end

    CliApp --> Codec
    CliApp --> ChessReg
    CliApp --> Engine
    CliApp --> Renderer
    CliApp --> Benchmarker
    ChessReg --> SdkClient
    ChessReg --> RemoteWire
    Codec --> RemoteWire
    Codec --> AstMapper
    AstMapper --> Domain
    Engine --> Domain
    Benchmarker --> Codec
    Benchmarker --> FlatCodec
```

---

## STVN Schema & Bit-Width Design

The canonical schema definition is located at `src/main/resources/schemas/chess_turn.gaming.stvn_d`. STVN minimizes wire footprint by packing domain-constrained numeric types and enums to their exact required bit widths:

```stvn
{
  // chess_turn.gaming.stvn_d
  :meta {
    #name "chess_turn"
    #domain "gaming"
    #kind #DEFS
  }

  :defs {
    :package :gaming/chess {
      // --- Board Coordinates & Pieces ---
      :File             :Enum [ #A #B #C #D #E #F #G #H ]
      :Rank             { #unsigned #size 4 #minIncl 1 #maxExcl 9 } :Int
      :Square           :Tuple( :File :Rank )
      :AlgebraicSquare  { #regex "^[a-h][1-8]$" } :String
      :SquareIndex      { #unsigned #size 6 } :Int

      :Color            :Enum [ #WHITE #BLACK ]
      :PieceRole        :Enum [ #PAWN #KNIGHT #BISHOP #ROOK #QUEEN #KING ]
      :Piece            :Tuple( :Color :PieceRole )

      // --- Move Semantics & Promotion Rules ---
      :PromotionRole    { #filterExcl [ #PAWN #KING ] } :PieceRole
      :PromotionOption  :Option( :PromotionRole )
      :IsCapture        :Boolean
      :HalfmovesSincePawnOrCapture { #unsigned #size 7 #maxExcl 101 } :Int
      :SanMoveString    { #minSize 1 #maxSize 8 } :String
      :Move             :Tuple( :Square :Square :PromotionOption :IsCapture :HalfmovesSincePawnOrCapture )

      // --- Turn Evaluation & State Tracking ---
      :TurnNumber       { #unsigned #size 10 #minIncl 1 } :Int
      :FenStringFixed   { #minSize 1 #maxSize 128 } :String
      :ForsythEdwardsNotation :FenStringFixed
      :CentipawnEvaluation { #size 16 } :Int
      :TurnState        :Tuple( :TurnNumber :Color :Move :ForsythEdwardsNotation :CentipawnEvaluation )

      // --- Match Metadata & Outcomes ---
      :MatchId          { #minSize 1 #maxSize 64 } :String
      :PlayerName       { #minSize 1 #maxSize 64 } :String
      :WhitePlayer      :PlayerName
      :BlackPlayer      :PlayerName
      :TerminalOutcome  :Enum [ #WHITE_WIN #BLACK_WIN #DRAW ]
      :MatchResult      :Option( :TerminalOutcome )
      :GameHistory      :Tuple( :MatchId :WhitePlayer :BlackPlayer :Seq( :TurnState ) :MatchResult )
    }
  }
}
```

### Bit-Width Allocation Rationale

| Type Name                      | STVN Type                                            | Valid Range                         | Wire Bits | Engineering Rationale                                                                                                                                                                                                                                    |
|:-------------------------------|:-----------------------------------------------------|:------------------------------------|:----------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `:Rank`                        | `{ #unsigned #size 4 #minIncl 1 #maxExcl 9 } :Int`   | $1 \dots 8$ ($[1, 9)$)              | 4 bits    | Standard chessboard ranks span 1 to 8. A 4-bit unsigned integer supports 16 states ($0 \dots 15$), tightly containing 8 ranks within a half-open discrete interval $[1, 9)$.                                                                             |
| `:SquareIndex`                 | `{ #unsigned #size 6 } :Int`                         | $0 \dots 63$                        | 6 bits    | Linear board index across 64 squares without redundant `W003` bounds.                                                                                                                                                                                    |
| `:AlgebraicSquare`             | `{ #regex "^[a-h][1-8]$" } :String`                  | `"a1"` to `"h8"`                    | Variable  | Two-character algebraic coordinate constrained by POSIX/ECMA anchor pattern.                                                                                                                                                                             |
| `:HalfmovesSincePawnOrCapture` | `{ #unsigned #size 7 #maxExcl 101 } :Int`            | $0 \dots 100$ ($[0, 101)$)          | 7 bits    | FIDE Article 9.3 (50-move rule) triggers after 50 full moves (100 plies) without pawn move or capture. A 7-bit unsigned integer ($0 \dots 127$) precisely bounds the 100-ply limit within $[0, 101)$ without redundant `#minIncl 0`.                    |
| `:TurnNumber`                  | `{ #unsigned #size 10 #minIncl 1 } :Int`             | $1 \dots 1023$                      | 10 bits   | Classical chess matches average 40–80 plies; the longest historical tournament match was 538 plies (Nikolić vs. Arsović, 1989). 10-bit unsigned integer ($0 \dots 1023$) provides 1.9x safety margin over the longest historical game.                    |
| `:CentipawnEvaluation`         | `{ #size 16 } :Int`                                  | $-32,768 \dots 32,767$              | 16 bits   | Engine evaluations are expressed in centipawns ($100 = 1.0\text{ pawn}$). Positional advantages range between $\pm 1,500$; mate scores use sentinels ($\pm 10,000$). Factorized 16-bit signed integer covers all evaluations while enforcing Universal Unsigned Zero (`0`, `0x0`, `0b0`, `0o0` valid; `-0`, `-0x0`, `-0b0`, `-0o0` rejected with `E009`). |
| `:File`                        | `:Enum [8]`                                          | `#A` to `#H`                        | 3 bits    | 8 board files fit within a 3-bit discriminant.                                                                                                                                                                                                           |
| `:Color`                       | `:Enum [2]`                                          | `#WHITE`, `#BLACK`                  | 1 bit     | 2 player colors fit in a single bit.                                                                                                                                                                                                                     |
| `:PieceRole`                   | `:Enum [6]`                                          | `#PAWN` to `#KING`                  | 3 bits    | 6 piece roles fit in a 3-bit discriminant.                                                                                                                                                                                                               |
| `:PromotionRole`               | `PieceRole` (Subset)                                 | `#KNIGHT` to `#QUEEN`               | 3 bits    | Nominal subset filtering (`#filterExcl [ #PAWN #KING ]`) excludes pawn and king, preserving root ordinals.                                                                                                                                               |
| `:IsCapture`                   | `:Boolean`                                           | `#TRUE`, `#FALSE`                   | 1 bit     | Binary capture flag.                                                                                                                                                                                                                                     |
| `:TerminalOutcome`             | `:Enum [3]`                                          | `#WHITE_WIN`, `#BLACK_WIN`, `#DRAW` | 2 bits    | 3 terminal outcome variants fit in 2 bits.                                                                                                                                                                                                               |
| `:SanMoveString`               | `{ #minSize 1 #maxSize 8 } :String`                  | $1 \dots 8$ chars                   | Variable  | SAN moves require at most 7 characters (e.g., `exd8=Q#`). Bounded to 8 characters to prevent unbounded memory allocation under `STVN_LANGUAGE_SPEC.md` § 5.1.5 & § 6.1 character sizing governance.                                                      |
| `:FenStringFixed`              | `{ #minSize 1 #maxSize 128 } :String`                | $1 \dots 128$ chars                 | Variable  | Standard FEN representation requires at most 90 characters. Bounded to 128 characters to prevent unbounded memory allocation.                                                                                                                            |
| `:PlayerName`                  | `{ #minSize 1 #maxSize 64 } :String`                 | $1 \dots 64$ chars                  | Variable  | Player names bounded to 64 UTF-8 characters.                                                                                                                                                                                                             |
| `:MatchId`                     | `{ #minSize 1 #maxSize 64 } :String`                 | $1 \dots 64$ chars                  | Variable  | Match identifier bounded to 64 ASCII/UTF-8 characters.                                                                                                                                                                                                   |

---

## Wire Size Benchmarking

Quantitative wire size comparison executed across canonical matches using `ChessWireBenchmarker`:

### 1. Paul Morphy's 1858 Opera Game (33 plies)

| Wire Format                     |  Raw Bytes  | Bytes / Ply | GZIP Compressed Bytes | STVN Size Delta |
|:--------------------------------|:-----------:|:-----------:|:---------------------:|:---------------:|
| **STVN Binary (Strategy 0x87)** | **2,994 B** | **90.73 B** |      **1,231 B**      |  **BASELINE**   |
| JSON (Compact)                  |   8,915 B   |  270.15 B   |        1,045 B        |     +66.4%      |
| JSON (Pretty)                   |  14,393 B   |  436.15 B   |        1,149 B        |     +79.2%      |
| Raw Flat Binary (No Schema)     |   2,537 B   |   76.88 B   |         718 B         |     -18.0%      |

### 2. Kasparov vs Deep Blue 1997 Game 6 (37 plies)

| Wire Format                     |  Raw Bytes  | Bytes / Ply | GZIP Compressed Bytes | STVN Size Delta |
|:--------------------------------|:-----------:|:-----------:|:---------------------:|:---------------:|
| **STVN Binary (Strategy 0x87)** | **3,474 B** | **93.89 B** |      **1,379 B**      |  **BASELINE**   |
| JSON (Compact)                  |  10,098 B   |  272.92 B   |        1,144 B        |     +65.6%      |
| JSON (Pretty)                   |  16,236 B   |  438.81 B   |        1,271 B        |     +78.6%      |
| Raw Flat Binary (No Schema)     |   2,956 B   |   79.89 B   |         796 B         |     -17.5%      |

### 3. Synthetic Randomized Match (100 plies)

| Wire Format                     |  Raw Bytes  | Bytes / Ply | GZIP Compressed Bytes | STVN Size Delta |
|:--------------------------------|:-----------:|:-----------:|:---------------------:|:---------------:|
| **STVN Binary (Strategy 0x87)** | **8,725 B** | **87.25 B** |      **3,402 B**      |  **BASELINE**   |
| JSON (Compact)                  |  26,802 B   |  268.02 B   |        2,786 B        |     +67.4%      |
| JSON (Pretty)                   |  43,335 B   |  433.35 B   |        3,022 B        |     +79.9%      |
| Raw Flat Binary (No Schema)     |   7,440 B   |   74.40 B   |        2,028 B        |     -17.3%      |

> **Key Takeaway:** STVN Binary achieves a **~67.4% raw wire reduction over Compact JSON** and a **~79.9% reduction over Pretty JSON** while providing strong typed validation and cryptographic zero-trust schema verification.

---

## CLI Command Reference & Usage

The application provides a single unified entry point via `ChessCliApplication` supporting 7 subcommands and enforcing strict POSIX-compliant status codes:

### Exit Status Contract

| Exit Code | Classification           | Description                                                             |
|:---------:|:-------------------------|:------------------------------------------------------------------------|
|    `0`    | **Success**              | Command completed successfully.                                         |
|    `1`    | **I/O / Argument Error** | Invalid CLI arguments, missing parameters, or missing file paths.       |
|    `2`    | **Security Violation**   | Zero-trust integrity alert: `PoisonedRegistryPayloadException` raised.  |
|    `3`    | **Engine Violation**     | Chess rule error: `IllegalMoveException` or `PgnParseException` raised. |

### Subcommand Invocation Examples

```bash
# 1. Simulate a validated chess match and serialize to Strategy 0x07 binary (.stvn_b)
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=simulate game_output.stvn_b"

# 2. Verify binary schema SHA-256 hash integrity offline against bundled schema
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=verify game_output.stvn_b"

# 3. Publish bundled chess_turn.gaming.stvn_d (X-STVN-Expected-CAS: 0610b94e...) to a Pure-STVN Schema Registry
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=publish-schema http://127.0.0.1:8080"

# 4. Cold-verify a .stvn_b payload autonomously via GET /api/v1/schemas/wire-sha256/{typeHash} (0 local schemas)
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=verify game_output.stvn_b --registry http://127.0.0.1:8080"

# 5. Simulate zero-trust attack (corrupt header hash byte 6) and assert exit code 2
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=poison game_output.stvn_b"

# 6. Execute multi-format wire benchmarking suite across historical and synthetic games
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=benchmark"

# 7. Interactively replay a binary match in terminal with Unicode graphics
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=replay game_output.stvn_b --delay 300"

# 8. Replay in step-by-step mode with plain ASCII fallback for headless CI terminals
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=replay game_output.stvn_b --step --ascii"

# 9. Import standard PGN file, validate legal moves, and compile into Strategy 0x07 binary
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=pgn-import match.pgn match.stvn_b"
```

---

## Zero-Trust Security Model

STVN enforces cryptographic schema pinning at the binary frame boundary using **Strategy 0x07 (`ExplicitSha256`)**:

```
+---------------------------------------------------------------------------------------------------+
|                            STRATEGY 0x07 BINARY FRAME LAYOUT                                      |
+---------------------------------------------------------------------------------------------------+
| Bytes 0..3   | Magic Header: ASCII "STVN" (0x53, 0x54, 0x56, 0x4E)                                |
| Byte 4       | Control Byte: 0x87 (Bit 7 = CRC-32C, Bits 0..3 = Strategy 0x07 ExplicitSha256)     |
| Byte 5       | MetaControlByte: 0x00 (#BODY without document metadata)                            |
| Bytes 6..37  | 32-Byte SHA-256 Digest of root :GameHistory StvnSchema (2e4b82fd...)               |
| Bytes 38..N-4| Serialized Value Payload (Pure-IR StvnValue Nodes with bit-packed fields)          |
| Bytes N-4..N | 4-Byte IEEE 802.3 CRC-32C Trailer                                                  |
+---------------------------------------------------------------------------------------------------+
```

When a client decodes or opens a zero-copy flyweight reader on a `.stvn_b` binary file:

1. **Two-Hash Cryptographic Separation:** Repository 2/64 `.stvn_cas.stvn` shards pin the 64-hex **Document CAS Hash** of the flattened `chess_turn.gaming.stvn_d` module (`0610b94e7eaa6b04da9872a6011d4469870ee0e2a1556c06ff75530cacbdbb4d`), whereas Strategy `0x07` `.stvn_b` match frames embed the 32-byte per-`:Type` **Root Schema Wire Digest** of `:gaming/chess/GameHistory` (`2e4b82fdf50c9245ecdbfda202af932dd86c8e1596c929f18c4760aa2698999a`) in Bytes `6..37`.
2. **Autonomous Cold Wire Resolution (`RemoteStvnSchemaRegistry`):** When a cold consumer calls `ChessBinaryCodec.decode(stvnBinaryBytes, remoteRegistry)` holding zero local `.stvn_d` files and zero Document CAS strings, `StvnBinaryDecoder.open` extracts Bytes `6..37` and queries `GET /api/v1/schemas/wire-sha256/2e4b82fdf50c9245ecdbfda202af932dd86c8e1596c929f18c4760aa2698999a` via `StvnSchemaRegistryClient`.
3. **Dual Client-Side Preimage & `:Type` Digest Verification:** The client validates the downloaded schema through `StvnCatalogSchemaValidator` against `X-STVN-Document-CAS` (`0610b94e...`), recomputes `StvnSchemaHasher.computeSha256` across all `26` `:gaming/chess/*` nominal types, verifies `:gaming/chess/GameHistory` equals `2e4b82fd...`, and caches all `26` verified `StvnSchema` instances in `O(1)` memory.
4. **Fail-Closed Tamper Defense:** If a single bit in the `.stvn_b` header digest differs—or if a rogue registry returns mutated schema bytes or a valid schema whose `:Type` wire digest differs from `2e4b82fd...`—decoding halts immediately with `PoisonedRegistryPayloadException` before parsing body bytes.

---

## Interactive Terminal Replay Visualizer

The `replay` subcommand renders board frames with dynamic move highlighting, turn metrics, and material balance:

```
================================================================================
Turn: 7 | Active: WHITE | Move: h5 -> f7 (Qxf7#) | Eval: +100.00
FEN: r1bqkbnr/pppp1Qpp/2n5/4p3/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 0 4
--------------------------------------------------------------------------------
    a    b    c    d    e    f    g    h  
  +----+----+----+----+----+----+----+----+
8 | ♜ |    | ♝ | ♛ | ♚ | ♝ | ♞ | ♜ | 8
  +----+----+----+----+----+----+----+----+
7 | ♟ | ♟ | ♟ | ♟ |    | ♕ | ♟ | ♟ | 7
  +----+----+----+----+----+----+----+----+
6 |    |    | ♞ |    |    |    |    |    | 6
  +----+----+----+----+----+----+----+----+
5 |    |    |    |    | ♟ |    |    |    | 5
  +----+----+----+----+----+----+----+----+
4 |    |    | ♗ |    | ♙ |    |    |    | 4
  +----+----+----+----+----+----+----+----+
3 |    |    |    |    |    |    |    |    | 3
  +----+----+----+----+----+----+----+----+
2 | ♙ | ♙ | ♙ | ♙ |    | ♙ | ♙ | ♙ | 2
  +----+----+----+----+----+----+----+----+
1 | ♖ | ♘ | ♗ |    | ♔ |    |    | ♖ | 1
  +----+----+----+----+----+----+----+----+
    a    b    c    d    e    f    g    h  
Material Balance: White captured 1 pawn(s) | Black captured 0 piece(s)
================================================================================
```

---

## PGN Import & Interoperability

The zero-dependency `PgnParser` imports standard FIDE PGN records into validated `GameHistory` models:

- Parses standard header tags (`[Event ""]`, `[White ""]`, `[Black ""]`, `[Result ""]`).
- Strips inline comments (`{ ... }`), line comments (`; ...`), annotations (`!`, `?`), and NAGs (`$1`).
- Resolves Standard Algebraic Notation (SAN) with full disambiguation by file (`Nbd7`), rank (`R1d2`), or both (`Qh4e1`).
- Normalizes castling syntax variations (`O-O`, `0-0`, `O-O-O`, `0-0-0`).
- Validates pawn promotion roles (`=Q`, `=R`, `=B`, `=N`).
- Rejects illegal moves with structured `IllegalMoveException` (exit code `3`).

---

## Build & Test Execution

### Prerequisites

- JDK 21 LTS or higher
- Maven 3.9+ (or included `./mvnw`)

### Build Commands

```bash
# Clean and compile with strict zero-warning enforcement (-Werror, -Xlint:all)
./mvnw clean compile

# Execute complete test suite (Domain, Engine, Codec, Hygiene, Real-Repository E2E, and Fuzzing)
./mvnw test

# Package executable JAR
./mvnw clean package

# Execute release profile dry-run (strict Java 21 compilation + doclint=all Javadoc JAR)
./mvnw clean compile javadoc:jar -Prelease
```

---

# Support

**Website:** <https://github.com/chaotic3quilibrium/stvnadore-app-showcase-chess>

**Email:** [jim.oflaherty.jr@gmail.com](mailto:jim.oflaherty.jr+sacrms@gmail.com)

---

## License

### [GNU AFFERO GENERAL PUBLIC LICENSE](https://github.com/chaotic3quilibrium/stvnadore-app-showcase-chess/blob/main/LICENSE.md)

The stvnadore-app-showcase-chess files are free software: you can redistribute it and/or modify it under the terms of the GNU Affero General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

You should have received a copy of the [GNU Affero General Public License](https://www.gnu.org/licenses/agpl-3.0.en.html) along with this program. If not, see <https://www.gnu.org/licenses/>.

---

### REALLY HATE the GNU AFFERO GENERAL PUBLIC LICENSE, a.k.a. AGPLv3?

- It was chosen entirely because of Amazon's/AWS's (and many other wealthy corporations) historic abuses and exploitation of FOSS (Free Open Source Software)
- No Worries, I'd Love to Work with You

If the AGPLv3 doesn't work for you, I would LOVE to work with you to generate a **custom/different/commercial/non-profit/government license** for stvnadore-app-showcase-chess.

Please email: <jim.oflaherty.jr+sacrml@gmail.com>, letting us know what license you would prefer. I am happy to discuss this with you.

---

### FYI, I'd prefer to move stvnadore-app-showcase-chess to an Apache 2.0 license

---

### I'm not looking to win the lottery, I just don't want to work for free

---

# Version History

## v2.1.0

- 2026.12.24
- Migrated `ChessSchemaRegistryClient` onto unshaded `stvnadore-repository-client:2.1.0` (`StvnSchemaRegistryClient` and `RemoteStvnSchemaRegistry`) under `SOUNDNESS_BOUNDARIES.md` Tier 1 `@NullMarked` rules, excising all `com.fasterxml.jackson.*` imports, `application/json` payloads, and duplicate DTOs (`PublishResultDto`, `CompileDiagnosticDto`, `SchemaRegistryException`) from `org.stvnadore.chess.client.*` and all registry/E2E test suites while scoping `jackson-databind` strictly to `ChessWireBenchmarker` (`TC-HYGIENE-04`).
- Added static autonomous cold-consumer entry points `ChessBinaryCodec.decode(byte[], StvnBinaryDecoder.StvnSchemaRegistry)`, `decode(ByteBuffer, StvnBinaryDecoder.StvnSchemaRegistry)`, and `openRootTuple(ByteBuffer, StvnBinaryDecoder.StvnSchemaRegistry)`, plus `ChessCliApplication` `publish-schema <registry_url> [--dry-run]` and `verify <file.stvn_b> --registry <url>` workflows.
- Certified live end-to-end Pure-STVN publication (`X-STVN-Expected-CAS: 0610b94e7eaa6b04da9872a6011d4469870ee0e2a1556c06ff75530cacbdbb4d`), cold Strategy `0x07` (`2e4b82fdf50c9245ecdbfda202af932dd86c8e1596c929f18c4760aa2698999a`) resolution of Paul Morphy's 33-ply 1858 Opera Game (`2,995` bytes) via `GET /api/v1/schemas/wire-sha256/{typeHash}` against `stvnadore-repository-server:2.1.0`, post-shutdown `O(1)` cached decoding, `0`-based USV/`#None` `CompileDiagnostic` coordinate pinning, and rogue-registry `PoisonedRegistryPayloadException` defense.

## v2.0.1

- 2026.12.18
- Aligned with `stvnadore-core:2.0.1` and `stvnadore-repository:2.0.1` while preserving 100% bitwise invariance of the root `:gaming/chess/GameHistory` Strategy `0x07` wire SHA-256 digest (`2e4b82fdf50c9245ecdbfda202af932dd86c8e1596c929f18c4760aa2698999a`), the flattened `chess_turn.gaming.stvn_d` 2/64 `.stvn_cas.stvn` CAS SHA-256 digest (`0610b94e7eaa6b04da9872a6011d4469870ee0e2a1556c06ff75530cacbdbb4d`), and measured 100-ply wire benchmarks (`8,725` raw bytes / `3,402` GZIP bytes).
- Certified 4-package (`55`-symbol) Standard Library Prelude engine-telemetry & Strategy `0x08` `.stvn_bd` registry interoperability alongside `stvnadore-core:2.0.1` and `stvnadore-repository:2.0.1`—covering neural/Stockfish Win/Draw/Loss `:Probability` distributions, `:FiniteFloat32` / `:Ieee754Float32` forced-mate (`#POSITIVE_INFINITY`, `#NEGATIVE_INFINITY`) and pruned-variation (`#NAN`) evaluations, RFC 8259 browser JSON telemetry (`:JsonRfc8259Float64` including `#NEGATIVE_ZERO`), bit-exact GPU NaN diagnostics (`:Ieee754BitExact32`), dynamic `StvnPrelude` vocabulary hygiene enforcement, and dual `application/stvn` + `application/stvn-bin` CAS retrieval via `ChessSchemaRegistryClient`.
- Certified Universal Unsigned Zero (`E009` / `ERR_INVALID_NUMERIC_LITERAL`) domain conformance across signed `:CentipawnEvaluation` (`{ #size 16 } :Int`), unsigned move-clock and board-coordinate fields (`:HalfmovesSincePawnOrCapture`, `:SquareIndex`, `:Rank`, `:TurnNumber`), implicit `:Option( :CentipawnEvaluation )` values, and `{ #ms } :TimeEpoch` match telemetry with astral USV coordinate pinning and $M == N$ sibling-turn fault isolation.
- Hardened `ChessMarkdownSnippetAndHygieneTest` prose and `chess_turn.gaming.stvn_d` Unix `LF` byte-hygiene gates.

## v2.0.0

- 2026.12.06
- Clean-sheet STVN 2.0.0 Pure-IR baseline (`stvnadore-core:2.0.0`, `stvnadore-repository:2.0.0`):
  - Defined canonical chess domain schema (`src/main/resources/schemas/chess_turn.gaming.stvn_d`) with 5-tier decimal facet ordering, prefix metadata, discrete half-open intervals (`#minIncl` / `#maxExcl`), `:Tuple`, and zero `W003` tautological facets.
  - Pinned root `:gaming/chess/GameHistory` Strategy `0x07` wire SHA-256 digest (`2e4b82fdf50c9245ecdbfda202af932dd86c8e1596c929f18c4760aa2698999a`) and flattened repository 2/64 `.stvn_cas.stvn` CAS SHA-256 digest (`0610b94e7eaa6b04da9872a6011d4469870ee0e2a1556c06ff75530cacbdbb4d`).
  - Migrated `ChessAstMapper` and `ChessBinaryCodec` exclusively to pure-IR (`StvnDocument`, `StvnDefsCatalog`, `StvnSchema`, `StvnValue`, `StvnMapper`, `StvnBinaryEncoder.encodeDefinitionsText`) with exact `BigInteger` perimeter narrowing (`intValueExact()`, `longValueExact()`) and zero ANTLR CST coupling.
  - Enforced Anti-Fragile Nominal Schema verification (`NominalSchemaMismatchException`), Strategy `0x87` (`ExplicitSha256` + CRC-32C) fail-closed header verification, and Strategy `0x88` (`SelfDescribingSchema` `#DEFS` + CRC-32C) `.stvn_bd` repository publication.
  - Verified FIDE canonical match round-trips (1858 Opera Game, 1851 Immortal Game, 1997 Kasparov vs. Deep Blue Game 6) and real in-process `SimpleSchemaRepositoryEngine` E2E integration under Java 21 LTS (`-Werror`, `-Xlint:all`, `doclint=all`).
