# STVN Architecture Specification: Chess Reference Application & VOP Domain Standards

**Document ID:** `STVN-SPEC-CHESS-01`  
**Status:** Canonical Architecture Specification  
**Version:** `2.1.0`  
**Target Repository:** `stvnadore-app-showcase-chess` (`ij_stvnadore_example_chess`)  
**Target Version Baseline:** `2.1.0`  
**Governing Standard:** Simplified Technical English (STE-01 through STE-07)  
**Foundational Baselines:** `STVN_LANGUAGE_SPEC.md` (`STVN-SPEC-LANG-02`), `STVN-VOP-MANIFESTO.md`, `SOUNDNESS_BOUNDARIES.md`, `STVN_REPOSITORY_SPEC.md` (`STVN-SPEC-REPO-03` `2.1.0`)  

---

**Table of Contents**

<!-- TOC -->
* [STVN Architecture Specification: Chess Reference Application & VOP Domain Standards](#stvn-architecture-specification-chess-reference-application--vop-domain-standards)
  * [1. Scope & Ecosystem Authority](#1-scope--ecosystem-authority)
    * [1.1 The Ecosystem Role of the Chess Showcase](#11-the-ecosystem-role-of-the-chess-showcase)
    * [1.2 Multi-Tier Integration Architecture](#12-multi-tier-integration-architecture)
  * [2. Domain-to-STVN Type Mapping Invariants (STVN 2.1.0 Standards)](#2-domain-to-stvn-type-mapping-invariants-stvn-210-standards)
    * [2.1 Board Coordinates & Scalar Factorization](#21-board-coordinates--scalar-factorization)
    * [2.2 Move Tracking & Discrete Half-Open Intervals](#22-move-tracking--discrete-half-open-intervals)
    * [2.3 String Cardinality Governance (`STVN_LANGUAGE_SPEC.md` § 5.1.5 & § 6.1)](#23-string-cardinality-governance-stvn_language_specmd--515---61)
  * [3. The Anti-Fragile Nominal Pure-IR Invariant](#3-the-anti-fragile-nominal-pure-ir-invariant)
    * [3.1 Prohibition of Blind Positional Indexing](#31-prohibition-of-blind-positional-indexing)
    * [3.2 Error Localization with `NominalSchemaMismatchException`](#32-error-localization-with-nominalschemamismatchexception)
  * [4. Zero-Trust Client Strategy 0x7 Wire Protocol](#4-zero-trust-client-strategy-0x7-wire-protocol)
    * [4.1 Byte 4 Control Byte Framing & Application Profile](#41-byte-4-control-byte-framing--application-profile)
    * [4.2 Zero-Trust Verification Pipeline](#42-zero-trust-verification-pipeline)
  * [5. Benchmarking Methodology & Quality Gates](#5-benchmarking-methodology--quality-gates)
    * [5.1 Throughput and Memory Baselines](#51-throughput-and-memory-baselines)
    * [5.2 Build Quality Gates](#52-build-quality-gates)
<!-- TOC -->

---

## 1. Scope & Ecosystem Authority

### 1.1 The Ecosystem Role of the Chess Showcase

The STVN Chess Showcase application (`stvnadore-app-showcase-chess`) serves as the canonical reference implementation of Value-Oriented Programming (VOP) and STVN wire protocols. Downstream microservices, client libraries, and distributed engines replicate its architectural patterns.

The chess reference application demonstrates four core capabilities:
1. **Domain Modeling with Zero Nulls:** Models the complete rules of chess under FIDE standards using immutable Java records and sealed algebraic types.
2. **Lossless Bidirectional Pure-IR Mapping:** Converts domain models to and from pure-IR `StvnValue` trees via `StvnMapper` with exact `BigInteger` perimeter narrowing (`intValueExact()`, `longValueExact()`).
3. **Zero-Trust Binary Framing:** Encodes game states using Binary Encoding Strategy `0x7` (`ExplicitSha256`) with IEEE 802.3 CRC-32C trailer validation.
4. **Pure-STVN Registry Client & Autonomous Wire Discovery:** Delegates through `stvnadore-repository-client:2.1.0` (`StvnSchemaRegistryClient` and `RemoteStvnSchemaRegistry`) with zero Jackson registry dependencies, publishing `.stvn_d` and Strategy `0x08` `.stvn_bd` schemas with `X-STVN-Expected-CAS` verification and resolving Strategy `0x07` wire frames autonomously via `GET /api/v1/schemas/wire-sha256/{typeHash}`.

```mermaid
flowchart LR
    Core["stvnadore-core:2.1.0 (Compiler, Pure IR, StvnRepoApi, Binary Codecs)"] --> RepoClient["stvnadore-repository-client:2.1.0 (Pure-STVN SDK and RemoteStvnSchemaRegistry)"]
    Core --> Chess["stvnadore-app-showcase-chess:2.1.0 (Reference Domain Model)"]
    RepoClient --> Chess
    RepoServer["stvnadore-repository-server:2.1.0 (Pure-STVN Javalin Edge and 2/64 CAS)"] <-->|"0x87 Control Plane, CAS, and /wire-sha256/ Lookup"| RepoClient
    Chess --> ClientApp["Downstream Domain Services (Consumer Implementations)"]
```

### 1.2 Multi-Tier Integration Architecture

The showcase integrates four ecosystem artifacts synchronized at baseline `2.1.0` with 100% SHA-256 wire and 2/64 CAS digest invariance across `2.0.0`, `2.0.1`, and `2.1.0`:
- **Core SDK Tier (`stvnadore-core:2.1.0`):** Supplies `StvnCompiler`, `StvnMapper`, `StvnSchemaFlattener`, `StvnCatalogSchemaValidator`, `StvnSchemaHasher`, `StvnBinaryEncoder`, `StvnBinaryDecoder`, the 4-package (`55`-symbol) Standard Library Prelude (`StvnPrelude`), bundled `repo_api_v1.stvn_repo.stvn_d` (`StvnRepoApi`), and pure `org.stvnadore.core.ir.*` records enforcing the Universal Unsigned Zero & Finite Numeric Domain Invariant (`E009` / `ERR_INVALID_NUMERIC_LITERAL`).
- **Pure-STVN Repository Client Tier (`stvnadore-repository-client:2.1.0`, `compile` scope):** Supplies unshaded JPMS module `org.stvnadore.repository.client` (`StvnSchemaRegistryClient`, `RemoteStvnSchemaRegistry`, `StvnRegistryClientConfig`, and Tier 1 `@NullMarked` sealed outcomes `HealthOutcome`, `PublishOutcome`, `SchemaFetchOutcome`, `SchemaDetailOutcome`) exchanging Strategy `0x07` (`0x87`) `application/stvn-bin; proto=1` and hermetic `application/stvn` frames with zero Jackson dependencies.
- **Pure-STVN Repository Server Tier (`stvnadore-repository-server:2.1.0`, `test` scope):** Provides 2/64 Content-Addressable Storage (CAS), indexes per-`:Type` `type_sha256` and `type_uuid_v8` wire digests in `schema_symbol_catalog` while excluding Prelude and `:org/stvnadore/repo/*` system symbols, serves all 12 `STVN-SPEC-REPO-03` Pure-STVN routes, and rejects invalid schemas at HTTP `422` in `0`-based USV coordinates.
- **Domain Showcase Tier (`stvnadore-app-showcase-chess:2.1.0`):** Integrates the FIDE move validation engine, pure-IR mapper, `ChessSchemaRegistryClient` facade (`0` Jackson imports), `ChessBinaryCodec` cold wire-registry decoders, scoped `ChessWireBenchmarker` (`jackson-databind` retained strictly for `--benchmark` JSON comparisons), and `ChessCliApplication`.

---

## 2. Domain-to-STVN Type Mapping Invariants (STVN 2.1.0 Standards)

The chess domain schema (`src/main/resources/schemas/chess_turn.gaming.stvn_d`) defines all types in `:package :gaming/chess`. Under STVN 2.1.0, the schema conforms to 5-tier decimal facet ordering, discrete half-open intervals, Universal Unsigned Zero numeric governance, and character cardinality rules.

Live Link: [Domain-to-STVN Type Mapping Invariants](https://mermaid.live/view#pako:eNqN1E2P2jAQBuC_MhourRRoEj4WXKlSCUTdw-4lqIeue3DjCVjr2KzjsOwi_ntFwsdKRRW5xFac552Zg3eYW0nIsND2NV8J52Ex444bAIBci6qaUQHSlkIZKJTWrDOP0mE6Dyrv7DOxThiPx7PouO2-KulXLF5vv_6DVH5zJsbpOB2eiej7NJkkNxCFyMkfjTRNJ8ngbKTTJIxn142Tk9V_njjO2mYerCQNqSItOf5mjB2b7Ha_wUK4Jfkdx3YB2eLnIyze1sRxzxhryvgIH491u8BxaoWTkFjrpDLCU8WxMZPoieMOOrWp1NKQhE6l3gkG0CmVuTe5hgg6pdjOt7mGCeyB3RvfVnaY3LWoRNv8GYSR8EPoorSbS1h8NezukhCF0U0Zi9oZyOilJpPTSe9f1aPwYy-34PON0LXwyhrIcuvO_qD1W3V0W5209XAvyXhVKHLnQQxbqlQma7RmAs3y8eBm3imz_D-dvdTCEXyBB7s5vA4jOfGjJ45sUa81fYJerwef4VX5FTzaUhmhYeqEkRcdA1w6JZF5V1OAJblSHLa4O6Ry9CsqiSMDjo5kve3mVlvHkZs9BrgW5pe15elvZ-vlClkhdEUB1mspPM2UWDpxOUJGkktsbTyyYSMg2-EWWTfshYcn7sejST-6m8TRIOyPh4MA35AdP0b9aNIfhINRPBrejSZxtA_wvanA1FoHSFJ56x7aC6S5R_Z_ARTGWts)

TinyURL Link: [Domain-to-STVN Type Mapping Invariants](https://tinyurl.com/kn38hv2p)

```mermaid
flowchart TD
    classDef domain fill:#E1F5FE,stroke:#0288D1,stroke-width:2px;
    classDef stvn fill:#E8F8F5,stroke:#1ABC9C,stroke-width:2px;
    classDef facet fill:#FFF9C4,stroke:#FBC02D,stroke-width:2px;

    Sub["Domain Model Field"]:::domain --> Target{"Target STVN Type"}:::facet

    Target -- "Board Coordinates" --> C1["{ #unsigned #size 4 #minIncl 1 #maxExcl 9 } :Int"]:::stvn
    Target -- "Clock and Halfmoves" --> C2["{ #unsigned #size 7 #maxExcl 101 } :Int"]:::stvn
    Target -- "Turn Sequence" --> C3["{ #unsigned #size 10 #minIncl 1 } :Int"]:::stvn
    Target -- "Evaluation Score" --> C4["{ #size 16 } :Int"]:::stvn
    Target -- "Text Identifiers" --> C5["{ #minSize 1 #maxSize N } :String"]:::stvn
    Target -- "Square / Move / Turn" --> C6[":Tuple( ... ) with Nominal Brand"]:::stvn
```

### 2.1 Board Coordinates & Scalar Factorization

The schema declares base `:Int` and `:String` types paired with prefix metadata facets ordered strictly by the STVN 2.1.0 5-tier decimal sequence:

1. **Board Column File (`:File`):**
   ```stvn
   :File :Enum [ #A #B #C #D #E #F #G #H ]
   ```
2. **Board Row Rank (`:Rank`):**
   - Declares a 4-bit unsigned integer constrained to ranks 1 through 8.
   - Enforces half-open discrete interval governance: `#minIncl 1 #maxExcl 9`.
   - Prohibits `#maxIncl` and `#minExcl` (`E011` / `ERR_DISCRETE_BOUND_KIND_PROHIBITED`).
   ```stvn
   :Rank { #unsigned #size 4 #minIncl 1 #maxExcl 9 } :Int
   ```
3. **Board Square (`:Square`, `:AlgebraicSquare`, `:SquareIndex`):**
   - Defined as a nominal tuple pairing `:File` and `:Rank`, alongside algebraic coordinate regex validation and 6-bit linear indexing without redundant `W003` bounds:
   ```stvn
   :File            :Enum [ #A #B #C #D #E #F #G #H ]
   :Rank            { #unsigned #size 4 #minIncl 1 #maxExcl 9 } :Int
   :Square          :Tuple( :File :Rank )
   :AlgebraicSquare { #regex "^[a-h][1-8]$" } :String
   :SquareIndex     { #unsigned #size 6 } :Int
   ```

### 2.2 Move Tracking & Discrete Half-Open Intervals

Discrete numeric types reject closed upper bounds (`#maxIncl`) and open lower bounds (`#minExcl`). All integer ranges use half-open intervals $[minIncl, maxExcl)$:

1. **Fifty-Move Rule Counter (`:HalfmovesSincePawnOrCapture`):**
   - Tracks plies since last capture or pawn move ($0 \le h \le 100$).
   - Formulated as a 7-bit unsigned integer with half-open bound $[0, 101)$ and zero redundant `#minIncl 0`:
   ```stvn
   :HalfmovesSincePawnOrCapture { #unsigned #size 7 #maxExcl 101 } :Int
   ```
2. **Turn Sequence Number (`:TurnNumber`):**
   - Tracks positive 1-based turn numbers ($t \ge 1$).
   - Formulated as a 10-bit unsigned integer:
   ```stvn
   :TurnNumber { #unsigned #size 10 #minIncl 1 } :Int
   ```
3. **Engine Evaluation Score (`:CentipawnEvaluation`):**
   - Represents engine advantage in centipawns ($-32768 \le eval \le 32767$).
   - Formulated as a 16-bit signed integer:
   ```stvn
   :CentipawnEvaluation { #size 16 } :Int
   ```
4. **Universal Unsigned Zero Invariant (`E009` / `ERR_INVALID_NUMERIC_LITERAL`):**
   - Unsigned zero across all four integer radices (`0`, `0x0`, `0b0`, `0o0`) lowers to canonical `BigInteger.ZERO` on `:HalfmovesSincePawnOrCapture`, `:SquareIndex`, and `:CentipawnEvaluation` (as well as `{ #ms } :TimeEpoch` match telemetry extensions).
   - Signed minus-zero integer literals (`-0`, `-0x0`, `-0b0`, `-0o0`, and multi-zero radix equivalents) fail closed at compile time across both signed `{ #size 16 } :Int` and unsigned `{ #unsigned ... } :Int` fields—taking strict precedence over `#minIncl 1` (`E012`) on `:Rank` and `:TurnNumber`—and emit `E009` (`ERR_INVALID_NUMERIC_LITERAL`) pinned strictly to the offending numeric literal token in USV code points while preserving $M == N$ sibling-turn fault isolation across `:Seq( :TurnState )`.
5. **Companion Engine & Browser JSON Telemetry Prelude Bridge (`STVN 2.1.0`):**
   - While `chess_turn.gaming.stvn_d` keeps match histories strictly discrete and bitwise-frozen, companion analysis and telemetry schemas import `:org/stvnadore/prelude` (`:Probability`), `:org/stvnadore/prelude/meta` (`:StvnPosixId64`, `:StvnDocumentKind`), `:org/stvnadore/prelude/ieee754` (`:FiniteFloat32`, `:Ieee754Float32`, `:JsonRfc8259Float64`), and `:org/stvnadore/prelude/ieee754/bits` (`:Ieee754BitExact32`).
   - Raw `-0.0` float tokens fail closed with `E009`, `#NAN` on `:JsonRfc8259Float64` and `0` payload on `(#SIGNALING_NAN #POSITIVE 0)` fail closed with `E012`, and direct-package `:use [ :org/stvnadore/prelude/ieee754 { #strip } ]` isolates child `:Ieee754BitExact32` symbols with `E030`.

### 2.3 String Cardinality Governance (`STVN_LANGUAGE_SPEC.md` § 5.1.5 & § 6.1)

Under `STVN_LANGUAGE_SPEC.md` § 5.1.5 & § 6.1, the `#size` facet represents physical memory bit-width and is prohibited on `:String`. Applying `#size` to `:String` emits `E008` / `ERR_STRING_CARDINALITY_PROHIBITED`. All string types express character capacity through logical `#minSize` and `#maxSize` bounds:

1. **Algebraic Move String (`:SanMoveString`):**
   ```stvn
   :SanMoveString { #minSize 1 #maxSize 8 } :String
   ```
2. **Match and Player Identifiers (`:MatchId`, `:PlayerName`):**
   ```stvn
   :MatchId    { #minSize 1 #maxSize 64 } :String
   :PlayerName { #minSize 1 #maxSize 64 } :String
   ```
3. **Board State String (`:FenStringFixed`, `:ForsythEdwardsNotation`):**
   ```stvn
   :FenStringFixed { #minSize 1 #maxSize 128 } :String
   :ForsythEdwardsNotation :FenStringFixed
   ```

---

## 3. The Anti-Fragile Nominal Pure-IR Invariant

### 3.1 Prohibition of Blind Positional Indexing

In Value-Oriented Programming (VOP), structural tuples must not be deserialized blindly. Code that accesses `tuple.elements().get(i)` without verifying element type and nominal schema creates fragile systems prone to `ClassCastException` and silent type confusion.

The repository establishes the **Anti-Fragile Nominal Pure-IR Invariant**:
- Every mapper, codec, and visitor must verify the nominal schema identity (`ast.schema().aliasName()`) before extracting fields.
- Mappers must verify that `ast.schema().aliasName()` matches expected nominal aliases (`:GameHistory`, `:TurnState`, `:Move`, `:Square`).
- Mappers must verify structural arity ($M == N$), assert typed child variants, and narrow `BigInteger` values strictly at the Java record perimeter via `intValueExact()` and `longValueExact()`.

### 3.2 Error Localization with `NominalSchemaMismatchException`

When a pure-IR `StvnValue` node fails nominal assertions, mappers must not crash with generic exceptions. Mappers must throw `NominalSchemaMismatchException`:

```java
package org.stvnadore.chess.codec;

public class NominalSchemaMismatchException extends RuntimeException {
  private final String expectedAlias;
  private final String actualAlias;
  private final String path;
  private final transient StvnValue offendingNode;
  ...
}
```

The exception pins:
1. **Expected Alias:** The nominal type expected by the domain model (e.g. `":Square"`).
2. **Actual Alias:** The alias found on the node, or `"<unnamed>"` if unbranded.
3. **Structural Path:** The exact path within the aggregate tree (e.g. `"turns[0].move.from"`).
4. **Offending Node:** The exact `StvnValue` pure-IR instance that triggered the failure.

---

## 4. Zero-Trust Client Strategy 0x7 Wire Protocol

The chess application uses Binary Encoding Strategy `0x7` (`ExplicitSha256`) for network replication, persistence, and inter-process communication, and Strategy `0x8` (`SelfDescribingSchema` `#DEFS`) for `.stvn_bd` binary schema publication.

Live Link: [Zero-Trust Client Strategy 0x7 Wire Protocol](https://mermaid.live/view#pako:eNqN019r2zAQAPCvcqgPzcA2suV_0ehD49i00GalKRvbvAfVviSijhVkeXVW-t2HHSejbIXpQXCS7qeThF5IoUoknKwq9VxshDbwMM91XgMAFJVomjmu4FlqhJWsKn6WsTTIAqsxWj0hP4tmbnbpjaH9LEuz4d6u-_gXUejiKGQZS-lJyIIoofQ_hFKusTEjksZZkE5PCIvjlCX_Ro5Q0z6utdht4IvUeCP2qjXfczKTtdD7YQwyLbYIhymY3EhjKrTTupSi_pCTH0eob1dun7s32AC1GYdbsZYFnC8fPi_OYUK7gAHtAr_vQqCdn_YA57y_yTeONzrgc0hUbbSqYIhpF0cwmUkD0UVyn9jMSyyYSTNseLE0Whhc74F20Xs0O9IBh1s0YuRHnVKYnM0-zb--l-6fThjaLOLAPHtIvVfKwNL8rJfFBrcClleXtheEMD-8z8RD_zH2VqXjOCN9eLk3eHDCWew4C9vn_dnsO1E8YQl3rUb7-h7uxL5SooRlJQts3qkzPFEL23ecBQf_UOh1mqYQU89hMF4gPGghK9QHqdDFEcK6JBZZa1kSbnSLFtmi3oo-JC_9kpyYDW4xJxxyorFsO7tQldI5yetXYpGdqL8ptT1ma9WuN4SvRNWgRdpdKQzOpVhr8WcJ1iXqRLW1ITwYBMJfSEe4TR3aN4954ZS50dRzfcriwLfInvBx0mXulPnUD70wiMKp575a5NdQQd1WlUWwlEbp28PnHv74628YNTCz)

TinyURL Link: [Zero-Trust Client Strategy 0x7 Wire Protocol](https://tinyurl.com/36x92y7n)

```mermaid
flowchart TD
    classDef wire fill:#F3E5F5,stroke:#7B1FA2,stroke-width:2px;
    classDef crc fill:#FFF3E0,stroke:#F57C00,stroke-width:2px;
    classDef digest fill:#E8F5E9,stroke:#388E3C,stroke-width:2px;

    subgraph WireLayout["Binary Wire Frame Layout (Little-Endian)"]
        H1["Bytes 0-3: Magic 'STVN' (0x53 0x54 0x56 0x4E)"]:::wire
        H2["Byte 4: Control Byte 0x87 (Bit 7=CRC-32C, Bits 0-3=Strategy 0x7)"]:::wire
        H3["Byte 5: MetaControlByte 0x00 (#BODY)"]:::wire
        H4["Bytes 6-37: 32-Byte Root StvnSchema SHA-256 Digest (2e4b82fd...)"]:::digest
        H5["Bytes 38..N-4: Bit-Packed Pure-IR Payload Slices"]:::wire
        H6["Bytes N-4..N: 4-Byte IEEE 802.3 CRC-32C Trailer"]:::crc
    end
```

### 4.1 Byte 4 Control Byte Framing & Application Profile

While the core STVN 2.1.0 binary specification supports both trailerless (`Bit 7 = 0`) and trailer-framed (`Bit 7 = 1`) streams, the chess showcase application adopts a zero-trust profile by default, emitting Byte 4 as `0x87` (Strategy `0x7` with mandatory Castagnoli CRC-32C) to demonstrate end-to-end transport integrity verification.

Strategy `0x7` wire frames specify Byte 4 and the leading header slice as follows:
- **Bits 0–3 (`0x7`):** Strategy Identifier (`ExplicitSha256`).
- **Bit 7 (`0x80`):** CRC-32C Trailer Sentinel (`1 = Present`). When combined with Strategy `0x7`, Byte 4 evaluates to `0x87`.
- **Byte 5 (`0x00`):** `MetaControlByte` declaring payload identity without dynamic header metadata fields (`#BODY`).
- **Bytes 6–37 (Per-`:Type` Root Wire Digest):** The 32-byte binary SHA-256 wire digest computed by `StvnSchemaHasher.computeSha256` over the resolved `:gaming/chess/GameHistory` root `StvnSchema` (`2e4b82fdf50c9245ecdbfda202af932dd86c8e1596c929f18c4760aa2698999a`), indexed in `schema_symbol_catalog.type_sha256`.
- **Repository Document CAS Hash (`.stvn_d` / `.stvn_bd`):** When `chess_turn.gaming.stvn_d` is flattened (`1,925` UTF-8 bytes) and published to `stvnadore-repository-server` with `X-STVN-Expected-CAS`, its canonical `#DEFS` Document CAS Hash evaluates to `0610b94e7eaa6b04da9872a6011d4469870ee0e2a1556c06ff75530cacbdbb4d` (`06/0610b94e7eaa6b04da9872a6011d4469870ee0e2a1556c06ff75530cacbdbb4d.stvn_cas.stvn`), indexed in `version_catalog.cas_hash`.

### 4.2 Zero-Trust Verification Pipeline

When reading an incoming binary stream, `ChessBinaryCodec` executes a four-stage zero-trust check across both local and cold `RemoteStvnSchemaRegistry` `decode` / `openRootTuple` entry points:
1. **Magic Byte Verification:** Confirms Bytes 0–3 equal ASCII `'STVN'` (`0x53 0x54 0x56 0x4E`) in Network Byte Order.
2. **CRC-32C Integrity Verification:** Computes the CRC-32C checksum over Bytes $0 \dots N-4$. Compares the result against the final 4 bytes. Any mismatch throws `MalformedPayloadException`.
3. **Autonomous Wire-Digest Lookup (`RemoteStvnSchemaRegistry`):** If the consumer holds zero local schemas (`ChessBinaryCodec.decode(bytes, remoteRegistry)`), extracts Bytes 6–37 (`2e4b82fd...`) and queries `GET /api/v1/schemas/wire-sha256/2e4b82fdf50c9245ecdbfda202af932dd86c8e1596c929f18c4760aa2698999a`, verifying the downloaded schema's Document CAS preimage (`X-STVN-Document-CAS: 0610b94e...`) via `StvnCatalogSchemaValidator` before indexing all `26` `:gaming/chess/*` nominal types in an `O(1)` `ConcurrentHashMap` cache.
4. **Cryptographic Root `:Type` Digest Parity:** Recomputes `StvnSchemaHasher.computeSha256` on the resolved `:gaming/chess/GameHistory` `StvnSchema` and compares all 32 bytes against Bytes 6–37. Any header tampering, CAS preimage tampering, or rogue `:Type` substitution fails closed with `PoisonedRegistryPayloadException`.

---

## 5. Benchmarking Methodology & Quality Gates

The chess showcase establishes performance and quality baselines to ensure production readiness across high-throughput game simulations.

### 5.1 Throughput and Memory Baselines

`ChessWireBenchmarker` measures 100-ply match serialization efficiency across four wire layouts (with full per-ply FEN snapshots):
1. `STVN Binary (Strategy 0x87)`: `8,725 bytes` (`3,402 bytes` GZIP; `67.4%` smaller than Compact JSON and `79.9%` smaller than Pretty JSON, including 32-byte SHA-256 root schema digest and 4-byte CRC-32C trailer).
2. `JSON (Compact)`: `26,802 bytes` (`2,786 bytes` GZIP).
3. `JSON (Pretty)`: `43,335 bytes` (`3,022 bytes` GZIP).
4. `Raw Flat Binary`: `7,440 bytes` (`2,028 bytes` GZIP; unframed primitives without schema identity or CRC-32C trailer).

**Performance Threshold (`ChessWireBenchmarkerTest`):** `ChessBinaryCodec` must achieve $\ge 50{,}000\text{ turns/second}$ for zero-copy flyweight `StvnTupleReader` decoding and Strategy `0x87` binary encoding, and $\ge 10{,}000\text{ turns/second}$ for full pure-IR `GameHistory` domain hydration.

### 5.2 Build Quality Gates

The build configuration in `pom.xml` enforces:
- **Compiler Baseline:** Java 21 LTS (`<release>21</release>`).
- **Strict Diagnostics:** `-Werror`, `-Xlint:all`, `-Xlint:-processing`.
- **Javadoc Lint Enforcement:** `<failOnError>true</failOnError>`, `<failOnWarnings>true</failOnWarnings>`, `<doclint>all</doclint>`.
- **Null Safety:** Strict JSpecify 1.0.0 `@NullMarked` enforcement across all domain, client, and codec packages.
