# STVN Reference Implementation: Chess AI Developer Advantages

- **Document ID**: `STVN-GUIDE-CHESS-01`
- **Status**: Reference Architecture & Performance Guide  
- **Version**: 2.1.0
- **Target Repository**: `stvnadore-app-showcase-chess`

---

**Table of Contents**

<!-- TOC -->
* [STVN Reference Implementation: Chess AI Developer Advantages](#stvn-reference-implementation-chess-ai-developer-advantages)
  * [1. Executive Summary](#1-executive-summary)
  * [2. Wire Format Benchmarking & Efficiency Matrix](#2-wire-format-benchmarking--efficiency-matrix)
    * [Why STVN Binary Is 67.4% Smaller than Compact JSON (79.9% Smaller than Pretty JSON):](#why-stvn-binary-is-674-smaller-than-compact-json-799-smaller-than-pretty-json)
  * [3. Zero-Trust Cryptographic Schema Verification](#3-zero-trust-cryptographic-schema-verification)
    * [Protection Against Poisoned Payloads](#protection-against-poisoned-payloads)
  * [4. CLI Tooling & Workflows](#4-cli-tooling--workflows)
<!-- TOC -->

---

## 1. Executive Summary

The `stvnadore-app-showcase-chess` reference application demonstrates how Strongly Typed Value Notation (STVN) serves as an optimal wire format and runtime domain representation for complex game engines, machine learning pipelines, and distributed state replication.

Compared to untyped or fixed-schema representations (JSON, XML, Protocol Buffers, FlatBuffers, and custom binary formats), STVN provides:
1. **Zero-Copy Binary Performance**: Direct memory access via `StvnTupleReader` and `StvnBinaryDecoder`.
2. **Compact Zero-Trust Wire Efficiency**: Automatic sub-byte bit-packing, positional `:Tuple` layout, and nominal enum ordinals reduce 100-ply payloads by `67.4%` vs. Compact JSON and `79.9%` vs. Pretty JSON while adding full 32-byte SHA-256 schema verification and CRC-32C framing absent from raw `DataOutputStream` flat binary.
3. **Zero-Trust Cryptographic Soundness & Pure-STVN Discovery**: In-band SHA-256 schema hashing (Strategy `0x07 ExplicitSha256`) combined with Little-Endian CRC-32C trailer framing and Pure-STVN `RemoteStvnSchemaRegistry` lookup (`GET /api/v1/schemas/wire-sha256/{typeHash}`) enables cold consumers to resolve and verify unknown schemas autonomously with zero JSON/Jackson registry dependencies (`jackson-databind` is retained strictly inside `ChessWireBenchmarker` for `--benchmark` size comparisons).
4. **Lossless Pure-IR Translation**: Bidirectional translation between Standard Algebraic Notation (SAN), Forsyth-Edwards Notation (FEN), Portable Game Notation (PGN), and canonical STVN pure-IR `StvnValue` records.

---

## 2. Wire Format Benchmarking & Efficiency Matrix

The chess engine benchmarks full match game histories across standard formats:

| Format                               | Average Size (100 Plies) |    GZIP Size    | Encoding Strategy                           |               Zero-Trust Verification               |
|:-------------------------------------|:------------------------:|:---------------:|:--------------------------------------------|:---------------------------------------------------:|
| **JSON (Pretty)**                    |       43,335 bytes       |   3,022 bytes   | Text / UTF-8                                |                        None                         |
| **JSON (Compact)**                   |       26,802 bytes       |   2,786 bytes   | Text / UTF-8                                |                        None                         |
| **Flat Binary (`DataOutputStream`)** |       7,440 bytes        |   2,028 bytes   | Unframed Big-Endian Primitives              |                        None                         |
| **STVN Binary (`Strategy 0x87`)**    |     **8,725 bytes**      | **3,402 bytes** | **Post-Order Bit-Packed Pure IR + CRC-32C** | **32-Byte SHA-256 Schema Digest + CRC-32C Trailer** |

Live Link: [ChessWireBenchmarker](https://mermaid.live/view#pako:eNpFkctq40AQRX-lqJUNLdOWWs_FLOwwiwFnDA4JTDqLilSxmuhhWi1Qx_jfB9sRWdbhPgruGcu-Yixw8mVN1gXv7Ehb3QEAOOMaBo07pmG0XMFaymDfeNiRK2t4MZZhT77pqYKD-WIwHWy84wEW25qH4SrYcFfWLdlPtkuNc_IU0GQGeNX45_D3ERZ7y875pUYBM9r27YlK981-N-RgYzqy_g4OT8-P3wAWB2fJ8dGDnLJ0qfFt7vH3Ho23tzSChCD4BSqWUs6ad7LwqqIoigWESSZDAalSUkCWhvEbCjxaU2Hh7MgCW7YtXU88X90aXc0tayxAY8UfNDZOo-4uKPBE3b--b2en7cdjjcUHNQMLHE8VOX4wdLT0I-GuYrvtx85hEd8SsDjjhMVahatwHcaRTFIZJXGUCvRYxHKlojQOozBMUqWyXF0Eft1K5SpLVZ7neZrHa5lLmQjkyrje7u6D33a__AeP_5rI)

TinyURL Link: [ChessWireBenchmarker](https://tinyurl.com/mtttp76x)

```mermaid
xychart-beta
    title "Measured 100-Ply Match Wire Payload Size in Bytes (ChessWireBenchmarker)"
    x-axis ["JSON (Pretty)", "JSON (Compact)", "Flat Binary", "STVN Binary (Strategy 0x87)"]
    y-axis "Bytes" 0 --> 45000
    bar [43335, 26802, 7440, 8725]
```

### Why STVN Binary Is 67.4% Smaller than Compact JSON (79.9% Smaller than Pretty JSON):
* **Bit-Packed Coordinates & Ordinals**: `:Rank` (`4` bits), `:HalfmovesSincePawnOrCapture` (`7` bits), `:TurnNumber` (`10` bits), and `:File`/`:Color`/`:PieceRole` enum ordinals pack without JSON string or key overhead.
* **Centipawn Evaluations**: Stored as 16-bit signed integers (`{ #size 16 } :Int`) instead of floating-point JSON numbers, enforcing the Universal Unsigned Zero Invariant (`0`, `0x0`, `0b0`, `0o0` valid; signed minus-zero `-0`, `-0x0`, `-0b0`, `-0o0` rejected at compile time with `E009` / `ERR_INVALID_NUMERIC_LITERAL`).
* **Bounded Verbatim FEN Snapshots**: Each `:TurnState` carries a validated `:ForsythEdwardsNotation` (`{ #minSize 1 #maxSize 128 } :String`) board snapshot for O(1) random-access ply seeking alongside a 32-byte SHA-256 schema header and 4-byte CRC-32C trailer.
* **Omits String Keys**: Field keys are mapped structurally by index offset rather than serialized as repetitive object keys.
* **Companion Neural Engine & Browser JSON Telemetry (`55`-Symbol Prelude)**: Auxiliary analysis pipelines import the 4-package STVN 2.1.0 Standard Library Prelude (`:org/stvnadore/prelude`, `:org/stvnadore/prelude/meta`, `:org/stvnadore/prelude/ieee754`, `:org/stvnadore/prelude/ieee754/bits`) to encode `[0.0, 1.0]` WDL scores (`:Probability`), forced-mate / pruned-search sentinels (`:FiniteFloat32`, `:Ieee754Float32`), RFC 8259 browser JSON telemetry (`:JsonRfc8259Float64` with explicit `#NEGATIVE_ZERO` and compile-time `#NAN` rejection via `E012`), and GPU NaN register payloads (`:Ieee754BitExact32`) while keeping `chess_turn.gaming.stvn_d` 100% invariant.

---

## 3. Zero-Trust Cryptographic Schema Verification

Every `.stvn_b` bytecode payload emitted by `ChessBinaryCodec` embeds the 32-byte SHA-256 hash of its resolved `:gaming/chess/GameHistory` root schema in Byte 6 through 37:

```
[0..3]    Magic Preamble ("STVN")
[4]       Control Byte (0x87: Bit 7 = CRC-32C Trailer, Strategy 0x07 = ExplicitSha256)
[5]       MetaControlByte (0x00: #BODY without document metadata)
[6..37]   32-Byte SHA-256 Root StvnSchema Digest
[38..N-4] Bit-Packed Nominal Pure-IR Data Stream
[N-3..N]  4-Byte Little-Endian IEEE 802.3 CRC-32C Checksum Trailer
```

### Protection Against Poisoned Payloads
STVN `2.1.0` separates the **Document CAS Hash** of the flattened `chess_turn.gaming.stvn_d` module (`0610b94e7eaa6b04da9872a6011d4469870ee0e2a1556c06ff75530cacbdbb4d`, stored in 2/64 `.stvn_cas.stvn` shards) from the per-`:Type` **Strategy `0x07` Wire Digest** of `:gaming/chess/GameHistory` (`2e4b82fdf50c9245ecdbfda202af932dd86c8e1596c929f18c4760aa2698999a`, carried in Bytes `6..37`). When a cold consumer calls `ChessBinaryCodec.decode(stvnBytes, remoteRegistry)` via `stvnadore-repository-client:2.1.0`, `RemoteStvnSchemaRegistry` resolves `chess_turn.gaming.stvn_d` over `GET /api/v1/schemas/wire-sha256/2e4b82fd...`, verifies the flattened Document CAS preimage (`0610b94e...`) via `StvnCatalogSchemaValidator`, and recomputes `StvnSchemaHasher.computeSha256` locally before caching the `26` `:gaming/chess/*` types. If an adversary mutates the `.stvn_b` header or substitutes a tampered schema from a rogue registry, deserialization halts immediately with `PoisonedRegistryPayloadException`, preserving 5-tier facet ordering, discrete half-open intervals (`[1, 9)`, `[0, 101)`), Universal Unsigned Zero (`E009` / `ERR_INVALID_NUMERIC_LITERAL`), and strict zero-tab enforcement (`E001` / `ERR_TAB_CHARACTER_FORBIDDEN`).

```bash
# Verify poisoned payload rejection via CLI:
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=poison game_state.stvn_b"
# Output: SECURITY SUCCESS: PoisonedRegistryPayloadException correctly raised.
```

---

## 4. CLI Tooling & Workflows

The reference application provides a unified CLI (`ChessCliApplication`):

```bash
# 1. Simulate a validated match and write Strategy 0x07 binary output:
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=simulate game_state.stvn_b"

# 2. Publish bundled chess_turn.gaming.stvn_d (X-STVN-Expected-CAS: 0610b94e...) via Pure-STVN SDK:
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=publish-schema http://127.0.0.1:8080"

# 3. Cold-verify Strategy 0x07 binary autonomously via /api/v1/schemas/wire-sha256/{typeHash}:
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=verify game_state.stvn_b --registry http://127.0.0.1:8080"

# 4. Benchmark wire sizes against JSON and Flat Binary:
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=benchmark"

# 5. Import and validate an external PGN file:
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=pgn-import sample.pgn sample.stvn_b"

# 6. Replay and render match in Unicode ASCII:
./mvnw exec:java -D"exec.mainClass=org.stvnadore.chess.cli.ChessCliApplication" -D"exec.args=replay game_state.stvn_b"
```
