package org.stvnadore.chess;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnDiagnostic.DiagnosticSeverity;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.StvnSchemaHasher;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnSchema;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Permanent repository-wide Markdown hygiene, {@code ```stvn} snippet-compilation, Mermaid
 * diagram syntax, and {@code chess_turn.gaming.stvn_d} SHA-256 digest parity gate across all
 * tracked {@code .md} files in {@code ij_stvnadore_example_chess} (excluding {@code .git/**},
 * {@code temp/**}, {@code target/**}, and {@code build/**}).
 *
 * @since 2.0.1
 */
@NullMarked
class ChessMarkdownSnippetAndHygieneTest {

  private static final Path REPO_ROOT = resolveRepoRoot();
  private static final String CANONICAL_SCHEMA_REL_PATH = "src/main/resources/schemas/chess_turn.gaming.stvn_d";
  private static final String CANONICAL_SCHEMA_UNIT_NAME = "chess_turn.gaming.stvn_d";
  private static final String GAME_HISTORY_FQNI = ":gaming/chess/GameHistory";

  private static final Pattern STVN_BLOCK_PATTERN = Pattern.compile("```stvn\\s*\\n(.*?)```", Pattern.DOTALL);
  private static final Pattern FOREIGN_CODE_BLOCK_PATTERN =
      Pattern.compile("```(?!stvn\\b|mermaid\\b)[a-zA-Z0-9_+-]+\\s*\\n(.*?)```", Pattern.DOTALL);
  private static final Pattern MERMAID_BLOCK_PATTERN = Pattern.compile("```mermaid\\s*\\n(.*?)```", Pattern.DOTALL);
  private static final Pattern HEADING_PATTERN = Pattern.compile("(?m)^(#{1,6}\\s+.*)$");
  private static final Pattern NEGATIVE_HEADING_PATTERN =
      Pattern.compile("(?i)\\b(?:TRAP(?:\\s+\\d+)?|Invalid|Anti-Pattern|Negative\\s+Test\\s+Cases)\\b");
  private static final Pattern FILENAME_HINT_PATTERN =
      Pattern.compile("//\\s*(?:[A-Za-z0-9_ ]+:\\s*)?([a-zA-Z0-9_.-]+\\.stvn(?:_[a-z]+)?(?:\\.stvn)?)");
  private static final Pattern META_NAME_PATTERN =
      Pattern.compile(Pattern.quote(StvnVocabulary.FACET_KW_META_NAME) + "\\s+\"([a-zA-Z0-9_-]+)\"");
  private static final Pattern META_DOMAIN_PATTERN =
      Pattern.compile(Pattern.quote(StvnVocabulary.FACET_KW_META_DOMAIN) + "\\s+\"([a-zA-Z0-9_-]+)\"");
  private static final Pattern NEGATIVE_MARKER_PATTERN =
      Pattern.compile("(?i)(//\\s*FATAL:|//\\s*INVALID:|//\\s*Error\\b|TRAP\\s+\\d+|FATAL\\s+REJECTION)");
  private static final Pattern REJECTION_CONTEXT_PATTERN = Pattern.compile(
      "(?i)(removed|purged|excised|prohibited|rejected|legacy|anti-pattern|trap\\s+\\d+"
          + "|E025|E034|E037|E038|FENCE_DELIMITER_MISMATCH)"
  );

  /**
   * Pattern matching excised 1.x extensions, compound scalar/collection/temporal keywords,
   * pre-GA status headers, 2/62 sharding references, stale chess wire estimates, and deleted
   * Java symbols, assembled without embedding raw 1.x substrings in test source text.
   */
  private static final Pattern FORBIDDEN_1X_PROSE_PATTERN = Pattern.compile(
      "\\.stvn" + "_(?:f|df|incl|inclf|bin|bf|bdf)\\b"
          + "|\\.stvn" + "_cas(?!\\.stvn)|\\.cas\\.stvn\\b"
          + "|:(?:U" + "int[0-9]+\\b|I" + "nt(?:1|7|8|1" + "6|32|64|128)\\b|F" + "loat(?:32|64|Exact)\\b"
          + "|String" + "Fixed\\w*|String" + "NonEmpty\\w*|String[0-9]+\\b"
          + "|Seq" + "NonEmpty\\w*|Set" + "NonEmpty\\w*|Map" + "NonEmpty\\w*|Map" + "Inv\\w*"
          + "|Date" + "Time(?:Offset|Zoned|Audited)\\b|E" + "poch(?:Seconds|Millis|Micros|Nanos)\\b)"
          + "|\\B#unit\\b|\"\"\"->|:org/stvnadore/prelude/(?:Uuid|Sha256|Email)\\b"
          + "|[0-9]+\\.[0-9]+\\.[0-9]+-SNAPSHOT|(?i:\\b" + "depr" + "ecat\\w*)"
          + "|2\\.0\\.0-PROPOSAL|RFC Proposal|\\b2/62\\b|MCT\\s*§"
          + "|\\b2,154\\b|\\b2154\\b|(?i:halfmove\\s+delta)|(?i:81%\\s+smaller)"
          + "|\\b(?:Stvn" + "(?:FlattenWorkspaceAction|StringCapacityUtils|Type" + "Resolver|CanonicalDefinitionsResolver)"
          + "|DEFAULT_UNBOUNDED_STRING_CAPACITY"
          + "|openSelfDescribingBinary|UnsupportedStrategyException)\\b"
  );

  private static final Pattern CLOSED_FENCED_STRING_PATTERN =
      Pattern.compile("\"\"\"\\[([a-zA-Z0-9_-]{1,256})][ ]*\\n.*?\\[\\1]\"\"\"", Pattern.DOTALL);

  private static List<Path> markdownFiles = List.of();

  @TempDir
  static Path sharedTempDir = Paths.get(".");

  private static Path resolveRepoRoot() {
    Path cwd = Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
    if (Files.exists(cwd.resolve(CANONICAL_SCHEMA_REL_PATH))) {
      return cwd;
    }
    Path nested = cwd.resolve("ij_stvnadore_example_chess");
    if (Files.exists(nested.resolve(CANONICAL_SCHEMA_REL_PATH))) {
      return nested;
    }
    throw new IllegalStateException("Unable to locate ij_stvnadore_example_chess root from user.dir=" + cwd);
  }

  @BeforeAll
  static void discoverMarkdownFiles() throws IOException {
    try (Stream<Path> walk = Files.walk(REPO_ROOT)) {
      markdownFiles = walk
          .filter(Files::isRegularFile)
          .filter(p -> p.getFileName().toString().endsWith(".md"))
          .filter(ChessMarkdownSnippetAndHygieneTest::isTrackedDocumentationPath)
          .sorted(Comparator.comparing(p -> REPO_ROOT.relativize(p).toString().replace('\\', '/')))
          .toList();
    }
    assertFalse(markdownFiles.isEmpty(), "Expected tracked Markdown files in ij_stvnadore_example_chess");
    assertEquals(4, markdownFiles.size(),
        "Expected 4 tracked Markdown files in ij_stvnadore_example_chess, found: " + markdownFiles);
  }

  private static boolean isTrackedDocumentationPath(Path path) {
    Path rel = REPO_ROOT.relativize(path);
    for (Path part : rel) {
      String seg = part.toString();
      if (seg.equals(".git") || seg.equals("temp") || seg.equals("target") || seg.equals("build")) {
        return false;
      }
    }
    return true;
  }

  @Test
  @DisplayName("GATE-MD-01: Tracked Markdown files, .gitattributes, and .editorconfig enforce LF, EOF newline, zero tabs, and formatter immunity")
  void testLfEolZeroTabsAndEditorConfigProtection() throws IOException {
    List<String> violations = new ArrayList<>();

    Path editorConfig = REPO_ROOT.resolve(".editorconfig");
    assertTrue(Files.exists(editorConfig), "Missing root .editorconfig");
    byte[] ecBytes = Files.readAllBytes(editorConfig);
    assertZeroCrAndTrailingLf(".editorconfig", ecBytes, violations);
    String ecText = new String(ecBytes, StandardCharsets.UTF_8);
    assertTrue(
        ecText.contains("root = true")
            && ecText.contains("charset = utf-8")
            && ecText.contains("end_of_line = lf")
            && ecText.contains("insert_final_newline = true")
            && ecText.contains("[*.md]")
            && ecText.contains("ij_formatter_enabled = false")
            && ecText.contains("trim_trailing_whitespace = false"),
        ".editorconfig must enforce end_of_line = lf and disable IntelliJ formatter on [*.md]"
    );

    Path gitAttributes = REPO_ROOT.resolve(".gitattributes");
    assertTrue(Files.exists(gitAttributes), "Missing root .gitattributes");
    byte[] gaBytes = Files.readAllBytes(gitAttributes);
    assertZeroCrAndTrailingLf(".gitattributes", gaBytes, violations);
    String gaText = new String(gaBytes, StandardCharsets.UTF_8);
    assertTrue(
        Pattern.compile("(?m)^\\*\\s+text=auto\\s+eol=lf$").matcher(gaText).find(),
        ".gitattributes must enforce '* text=auto eol=lf'"
    );
    assertTrue(
        Pattern.compile("(?m)^\\*\\.md\\s+text\\s+eol=lf$").matcher(gaText).find(),
        ".gitattributes must enforce '*.md text eol=lf'"
    );
    assertTrue(
        Pattern.compile("(?m)^\\.editorconfig\\s+text\\s+eol=lf$").matcher(gaText).find(),
        ".gitattributes must enforce '.editorconfig text eol=lf'"
    );

    Path canonicalSchema = REPO_ROOT.resolve(CANONICAL_SCHEMA_REL_PATH);
    assertTrue(Files.exists(canonicalSchema), "Missing canonical schema resource: " + canonicalSchema);
    assertZeroCrAndTrailingLf(CANONICAL_SCHEMA_REL_PATH, Files.readAllBytes(canonicalSchema), violations);

    for (Path md : markdownFiles) {
      byte[] bytes = Files.readAllBytes(md);
      String rel = REPO_ROOT.relativize(md).toString().replace('\\', '/');
      assertZeroCrAndTrailingLf(rel, bytes, violations);

      String textWithoutFencedBodies = CLOSED_FENCED_STRING_PATTERN
          .matcher(new String(bytes, StandardCharsets.UTF_8))
          .replaceAll("");
      if (textWithoutFencedBodies.indexOf('\t') >= 0) {
        violations.add(rel + ": contains raw horizontal tab (0x09) outside closed STR-04 fenced string body");
      }
    }

    assertTrue(violations.isEmpty(), "Markdown/config EOL and tab hygiene violations:\n" + String.join("\n", violations));
  }

  private static void assertZeroCrAndTrailingLf(String label, byte[] bytes, List<String> violations) {
    for (int i = 0; i < bytes.length; i++) {
      if (bytes[i] == 0x0D) {
        violations.add(label + ": contains 0x0D (CR) byte at offset " + i);
        break;
      }
    }
    if (bytes.length > 0 && bytes[bytes.length - 1] != 0x0A) {
      violations.add(label + ": missing trailing LF (0x0A) newline at EOF");
    }
  }

  @Test
  @DisplayName("GATE-MD-02: Every fenced ```stvn block compiles under StvnParserConfig.STRICT with 0 errors and 0 W001/W002/W003 warnings")
  void testAllMarkdownStvnSnippetsCompileStrictlyWithZeroWarnings() throws IOException {
    List<String> failures = new ArrayList<>();
    int positiveCount = 0;

    for (Path md : markdownFiles) {
      String rel = REPO_ROOT.relativize(md).toString().replace('\\', '/');
      Path fileSandbox = sharedTempDir.resolve(rel.replace('/', '_').replace('.', '_'));
      Files.createDirectories(fileSandbox);

      String content = Files.readString(md, StandardCharsets.UTF_8);
      Matcher m = STVN_BLOCK_PATTERN.matcher(content);
      int idx = 0;
      while (m.find()) {
        String raw = m.group(1);
        String prefix = content.substring(0, m.start());
        int startLine = (int) prefix.lines().count() + 1;
        String trimmed = raw.trim();
        boolean isRoot = isRootEnclosedDocument(trimmed);
        boolean isNegative = isNegativeSnippet(prefix, trimmed);

        String virtualFile = resolveVirtualFilename(trimmed, isRoot, idx);
        if (!isNegative && isRoot && (virtualFile.endsWith(".stvn_d") || virtualFile.endsWith(".stvn_di"))) {
          Path staged = fileSandbox.resolve(virtualFile);
          Path parent = staged.getParent();
          if (parent != null) {
            Files.createDirectories(parent);
          }
          Files.writeString(staged, raw, StandardCharsets.UTF_8);
        }

        String toCompile = wrapFragmentIfNeeded(trimmed, isRoot, isNegative, idx);
        String effectiveFile = (!isNegative && !isRoot) ? wrappedFilename(trimmed, idx) : virtualFile;
        boolean isSystem = effectiveFile.endsWith(".stvn_cas.stvn")
            || toCompile.contains(StvnVocabulary.FACET_KW_META_DOMAIN + " \"stvn_cas\"")
            || effectiveFile.contains(".stvn_core.")
            || effectiveFile.contains(".stvn_ir.")
            || effectiveFile.contains(".stvn_repo.");
        StvnParserConfig cfg = isSystem ? StvnParserConfig.SYSTEM_STRICT : StvnParserConfig.STRICT;
        var result = StvnCompiler.compileToResult(toCompile, fileSandbox.resolve(effectiveFile).toString(), cfg);

        if (isNegative) {
          if (result.isSuccess() && !result.hasErrors()) {
            failures.add(rel + ":" + startLine + " (block #" + idx + ") negative snippet compiled unexpectedly");
          }
        } else {
          positiveCount++;
          boolean hasWarning = result.diagnostics().stream()
              .anyMatch(d -> d.severity() == DiagnosticSeverity.WARNING);
          if (!result.isSuccess() || result.hasErrors() || hasWarning) {
            failures.add(rel + ":" + startLine + " (block #" + idx + ", " + effectiveFile + ") -> "
                + result.diagnostics());
          }
        }
        idx++;
      }
    }

    assertTrue(failures.isEmpty(), "Markdown STVN snippet compilation failures:\n" + String.join("\n", failures));
    assertEquals(10, positiveCount, "Expected 10 positive ```stvn blocks across ij_stvnadore_example_chess Markdown files");
  }

  @Test
  @DisplayName("GATE-MD-03 & GATE-MD-04: Prose and Mermaid blocks contain zero excised 1.x tokens, drift estimates, unfenced triple quotes, or HTML/newline Mermaid hazards")
  void testProseVocabularyAndMermaidHygiene() throws IOException {
    List<String> violations = new ArrayList<>();
    for (Path md : markdownFiles) {
      String rel = REPO_ROOT.relativize(md).toString().replace('\\', '/');
      String content = Files.readString(md, StandardCharsets.UTF_8);

      String positiveOnly = stripNegativeStvnBlocksPreservingLines(content);
      scanForForbidden1xTokens(rel, positiveOnly, violations);

      String stvnAndProseOnly = replaceMatchesWithBlankLines(positiveOnly, FOREIGN_CODE_BLOCK_PATTERN);
      scanForUnfencedTripleQuotes(rel, stvnAndProseOnly, violations);

      Matcher mm = MERMAID_BLOCK_PATTERN.matcher(content);
      while (mm.find()) {
        int startLine = (int) content.substring(0, mm.start()).lines().count() + 1;
        String mermaid = mm.group(1);
        if (mermaid.contains("<br")
            || mermaid.contains("<i>")
            || mermaid.contains("\\\"")
            || mermaid.contains("\\n")) {
          violations.add(rel + ":" + startLine + " Mermaid block contains forbidden <br>, <i>, \\\", or \\n escape");
        }
      }
    }
    assertTrue(violations.isEmpty(), "Markdown prose/Mermaid hygiene violations:\n" + String.join("\n", violations));
  }

  @Test
  @DisplayName("GATE-MD-05: Live wire SHA-256 and flattened CAS SHA-256 of chess_turn.gaming.stvn_d plus 100-ply benchmarks match README and docs 1:1")
  void testCanonicalSchemaSha256DigestsAndBenchmarkParityInDocumentation()
      throws IOException, NoSuchAlgorithmException {
    Path schemaPath = REPO_ROOT.resolve(CANONICAL_SCHEMA_REL_PATH);
    assertTrue(Files.exists(schemaPath), "Missing canonical schema resource: " + schemaPath);
    String schemaSource = Files.readString(schemaPath, StandardCharsets.UTF_8);

    var compiled = StvnCompiler.compile(schemaSource, CANONICAL_SCHEMA_UNIT_NAME, StvnParserConfig.STRICT);
    assertTrue(compiled.isSuccess() && !compiled.hasErrors() && !compiled.hasWarnings(),
        () -> "chess_turn.gaming.stvn_d failed STRICT zero-warning compilation: " + compiled.diagnostics());

    StvnDocument doc = compiled.document().orElseThrow();
    StvnSchema gameHistorySchema = doc.defs().findType(GAME_HISTORY_FQNI)
        .orElseThrow(() -> new AssertionError("Missing " + GAME_HISTORY_FQNI + " in chess_turn.gaming.stvn_d"));

    String wireSha256 = HexFormat.of().formatHex(StvnSchemaHasher.computeSha256(gameHistorySchema));
    assertTrue(wireSha256.startsWith("2e4b82fd"),
        "Unexpected root :gaming/chess/GameHistory wire SHA-256 prefix: " + wireSha256);

    String flattenedPreimage = StvnSchemaFlattener.flatten(
        Map.of(CANONICAL_SCHEMA_UNIT_NAME, schemaSource),
        CANONICAL_SCHEMA_UNIT_NAME
    );
    byte[] casBytes = MessageDigest.getInstance("SHA-256")
        .digest(flattenedPreimage.getBytes(StandardCharsets.UTF_8));
    String flattenedCasSha256 = HexFormat.of().formatHex(casBytes);
    assertTrue(flattenedCasSha256.startsWith("0610b94e"),
        "Unexpected flattened chess_turn.gaming.stvn_d CAS SHA-256 prefix: " + flattenedCasSha256);

    List<String> hashTargets = List.of(
        "README.md",
        "docs/CHESS_DEVELOPER_ADVANTAGES.md",
        "docs/architecture/STVN_CHESS_SHOWCASE_SPEC.md"
    );
    List<String> expectedBenchmarkTokens = List.of("8,725", "3,402", "26,802", "43,335", "7,440");

    for (String relTarget : hashTargets) {
      String docText = Files.readString(REPO_ROOT.resolve(relTarget), StandardCharsets.UTF_8);
      assertTrue(docText.contains(wireSha256),
          relTarget + " must document exact root :gaming/chess/GameHistory wire SHA-256 (" + wireSha256 + ")");
      assertTrue(docText.contains(flattenedCasSha256),
          relTarget + " must document exact flattened .stvn_d CAS SHA-256 (" + flattenedCasSha256 + ")");
      for (String benchToken : expectedBenchmarkTokens) {
        assertTrue(docText.contains(benchToken),
            relTarget + " must document measured 100-ply ChessWireBenchmarker metric '" + benchToken + "'");
      }
    }
  }

  private static String stripLeadingLineComments(String text) {
    int idx = 0;
    int len = text.length();
    while (idx < len) {
      while (idx < len && Character.isWhitespace(text.charAt(idx))) {
        idx++;
      }
      if (idx + 1 < len && text.charAt(idx) == '/' && text.charAt(idx + 1) == '/') {
        int nl = text.indexOf('\n', idx);
        if (nl < 0) {
          return "";
        }
        idx = nl + 1;
      } else {
        break;
      }
    }
    return text.substring(idx);
  }

  private static boolean isRootEnclosedDocument(String trimmed) {
    String body = stripLeadingLineComments(trimmed);
    return body.startsWith("{") && body.endsWith("}");
  }

  private static boolean isNegativeSnippet(String markdownPrefix, String trimmedBlock) {
    if (NEGATIVE_MARKER_PATTERN.matcher(trimmedBlock).find()) {
      return true;
    }
    Matcher hm = HEADING_PATTERN.matcher(markdownPrefix);
    String lastHeading = "";
    int lastHeadingEnd = 0;
    while (hm.find()) {
      lastHeading = hm.group(1);
      lastHeadingEnd = hm.end();
    }
    if (!lastHeading.isEmpty() && NEGATIVE_HEADING_PATTERN.matcher(lastHeading).find()) {
      String sinceHeading = markdownPrefix.substring(lastHeadingEnd);
      boolean firstStvnUnderHeading = !sinceHeading.contains("```stvn");
      if (firstStvnUnderHeading && !trimmedBlock.contains("// VALID:")) {
        return true;
      }
    }
    return false;
  }

  private static String stripNegativeStvnBlocksPreservingLines(String content) {
    StringBuilder sb = new StringBuilder(content.length());
    Matcher m = STVN_BLOCK_PATTERN.matcher(content);
    int cursor = 0;
    while (m.find()) {
      sb.append(content, cursor, m.start());
      String prefix = content.substring(0, m.start());
      String trimmed = m.group(1).trim();
      if (isNegativeSnippet(prefix, trimmed)) {
        appendLineBreaksOnly(sb, m.group(0));
      } else {
        sb.append(m.group(0));
      }
      cursor = m.end();
    }
    sb.append(content, cursor, content.length());
    return sb.toString();
  }

  private static String replaceMatchesWithBlankLines(String content, Pattern pattern) {
    StringBuilder sb = new StringBuilder(content.length());
    Matcher m = pattern.matcher(content);
    int cursor = 0;
    while (m.find()) {
      sb.append(content, cursor, m.start());
      appendLineBreaksOnly(sb, m.group(0));
      cursor = m.end();
    }
    sb.append(content, cursor, content.length());
    return sb.toString();
  }

  private static void appendLineBreaksOnly(StringBuilder sb, String segment) {
    for (int i = 0; i < segment.length(); i++) {
      if (segment.charAt(i) == '\n') {
        sb.append('\n');
      }
    }
  }

  private static void scanForForbidden1xTokens(String rel, String positiveOnly, List<String> violations) {
    String[] lines = positiveOnly.split("\n", -1);
    for (int i = 0; i < lines.length; i++) {
      String line = lines[i];
      if (REJECTION_CONTEXT_PATTERN.matcher(line).find()) {
        continue;
      }
      Matcher fm = FORBIDDEN_1X_PROSE_PATTERN.matcher(line);
      if (fm.find()) {
        violations.add(rel + ":" + (i + 1) + " forbidden 1.x/drift token '" + fm.group() + "': " + line.trim());
      }
    }
  }

  private static void scanForUnfencedTripleQuotes(String rel, String stvnAndProseOnly, List<String> violations) {
    String[] lines = stvnAndProseOnly.split("\n", -1);
    for (int i = 0; i < lines.length; i++) {
      String line = lines[i];
      if (REJECTION_CONTEXT_PATTERN.matcher(line).find()) {
        continue;
      }
      int tq = 0;
      while ((tq = line.indexOf("\"\"\"", tq)) != -1) {
        boolean validOpen = (tq + 3 < line.length()) && line.charAt(tq + 3) == '[';
        boolean validClose = (tq > 0) && line.charAt(tq - 1) == ']';
        if (!validOpen && !validClose) {
          violations.add(rel + ":" + (i + 1) + " unfenced triple-quote token: " + line.trim());
          break;
        }
        tq += 3;
      }
    }
  }

  private static String resolveVirtualFilename(String trimmed, boolean isRoot, int idx) {
    Matcher fn = FILENAME_HINT_PATTERN.matcher(trimmed);
    if (fn.find()) {
      return fn.group(1);
    }
    String outerOnly = CLOSED_FENCED_STRING_PATTERN.matcher(trimmed).replaceAll("\"\"");
    Matcher nm = META_NAME_PATTERN.matcher(outerOnly);
    Matcher dm = META_DOMAIN_PATTERN.matcher(outerOnly);
    String stemName = nm.find() ? nm.group(1) : ("snippet_" + idx);
    String domainStem = dm.find()
        ? ("." + dm.group(1))
        : ((!isRoot || outerOnly.contains(StvnVocabulary.FACET_KW_META_DOMAIN)) ? ".spec" : "");
    if (outerOnly.contains(StvnVocabulary.FACET_KW_META_KIND + " " + StvnVocabulary.KIND_KW_DEFS_INCLUDE)) {
      return stemName + domainStem + ".stvn_di";
    }
    if (outerOnly.contains(StvnVocabulary.FACET_KW_META_KIND + " " + StvnVocabulary.KIND_KW_DEFS)) {
      return stemName + domainStem + ".stvn_d";
    }
    if (outerOnly.contains(StvnVocabulary.FACET_KW_META_KIND + " " + StvnVocabulary.KIND_KW_BODY_INCLUDE)) {
      return stemName + domainStem + ".stvn_i";
    }
    return stemName + domainStem + ".stvn";
  }

  private static String wrapFragmentIfNeeded(String trimmed, boolean isRoot, boolean isNegative, int idx) {
    if (isNegative || isRoot) {
      return trimmed;
    }
    if ((trimmed.contains(StvnVocabulary.KEYWORD_TYPE) && trimmed.contains(StvnVocabulary.KEYWORD_BODY))
        || (trimmed.contains(StvnVocabulary.KEYWORD_DEFS)
            && (trimmed.contains(StvnVocabulary.KEYWORD_TYPE) || trimmed.contains(StvnVocabulary.KEYWORD_BODY)))) {
      return "{\n" + trimmed + "\n}";
    }
    if (trimmed.startsWith(StvnVocabulary.KEYWORD_DEFS)) {
      return "{\n  " + StvnVocabulary.KEYWORD_META + " { "
          + StvnVocabulary.FACET_KW_META_NAME + " \"snippet_" + idx + "\" "
          + StvnVocabulary.FACET_KW_META_DOMAIN + " \"spec\" "
          + StvnVocabulary.FACET_KW_META_KIND + " " + StvnVocabulary.KIND_KW_DEFS_INCLUDE + " }\n"
          + trimmed + "\n}";
    }
    return "{\n  " + StvnVocabulary.KEYWORD_META + " { "
        + StvnVocabulary.FACET_KW_META_NAME + " \"snippet_" + idx + "\" "
        + StvnVocabulary.FACET_KW_META_DOMAIN + " \"spec\" "
        + StvnVocabulary.FACET_KW_META_KIND + " " + StvnVocabulary.KIND_KW_DEFS + " }\n  "
        + StvnVocabulary.KEYWORD_DEFS + " {\n    "
        + trimmed + "\n  }\n}";
  }

  private static String wrappedFilename(String trimmed, int idx) {
    if ((trimmed.contains(StvnVocabulary.KEYWORD_TYPE) && trimmed.contains(StvnVocabulary.KEYWORD_BODY))
        || (trimmed.contains(StvnVocabulary.KEYWORD_DEFS)
            && (trimmed.contains(StvnVocabulary.KEYWORD_TYPE) || trimmed.contains(StvnVocabulary.KEYWORD_BODY)))) {
      return "snippet_" + idx + ".stvn";
    }
    if (trimmed.startsWith(StvnVocabulary.KEYWORD_DEFS)) {
      return "snippet_" + idx + ".spec.stvn_di";
    }
    return "snippet_" + idx + ".spec.stvn_d";
  }
}
