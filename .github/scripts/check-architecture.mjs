import { execFileSync } from "node:child_process";
import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { pathToFileURL } from "node:url";

export const MAX_LINES = 500;

const LAYER_GUARD_DIRS = [
  "app/src/main/java/com/geomind/app/ui",
  "app/src/main/java/com/geomind/app/viewmodel"
];

const FORBIDDEN_LAYER_PATTERNS = [
  {
    name: "DAO 直接依赖",
    regex: /\bcom\.geomind\.app\.data\.dao\b/
  },
  {
    name: "GeoMindDatabase 直接依赖",
    regex: /\bGeoMindDatabase\b/
  }
];

export function countLines(text) {
  if (!text) return 0;
  const normalized = text.replace(/\r\n/g, "\n");
  const trimmed = normalized.endsWith("\n") ? normalized.slice(0, -1) : normalized;
  if (trimmed.length === 0) return 0;
  return trimmed.split("\n").length;
}

export function evaluateLineCountRule({ path, baseLines, headLines, maxLines = MAX_LINES }) {
  if (headLines > maxLines && headLines > baseLines) {
    return {
      ok: false,
      path,
      baseLines,
      headLines,
      delta: headLines - baseLines,
      message: `${path}: ${baseLines} -> ${headLines} 行（超过 ${maxLines} 行红线且较基准增长 +${headLines - baseLines} 行，请先拆分文件）`
    };
  }
  return {
    ok: true,
    path,
    baseLines,
    headLines,
    delta: headLines - baseLines,
    note: headLines > maxLines
      ? `${path}: ${baseLines} -> ${headLines} 行（历史超标文件未增长，允许继续逐步拆小）`
      : null
  };
}

export function scanLayerViolationsInText(filePath, content) {
  const violations = [];
  const lines = content.replace(/\r\n/g, "\n").split("\n");
  let inBlockComment = false;

  lines.forEach((rawLine, index) => {
    let line = rawLine;
    if (inBlockComment) {
      const endIdx = line.indexOf("*/");
      if (endIdx === -1) return;
      line = line.slice(endIdx + 2);
      inBlockComment = false;
    }

    while (true) {
      const startIdx = line.indexOf("/*");
      if (startIdx === -1) break;
      const endIdx = line.indexOf("*/", startIdx + 2);
      if (endIdx === -1) {
        line = line.slice(0, startIdx);
        inBlockComment = true;
        break;
      }
      line = line.slice(0, startIdx) + " " + line.slice(endIdx + 2);
    }

    const slashCommentIdx = line.indexOf("//");
    if (slashCommentIdx !== -1) {
      line = line.slice(0, slashCommentIdx);
    }

    for (const rule of FORBIDDEN_LAYER_PATTERNS) {
      if (rule.regex.test(line)) {
        violations.push({
          filePath,
          lineNumber: index + 1,
          ruleName: rule.name,
          snippet: rawLine.trim()
        });
      }
    }
  });

  return violations;
}

function walkKotlinFiles(rootDir, currentDir = rootDir, result = []) {
  let entries;
  try {
    entries = readdirSync(currentDir);
  } catch {
    return result;
  }
  for (const entry of entries) {
    const fullPath = join(currentDir, entry);
    const st = statSync(fullPath);
    if (st.isDirectory()) {
      walkKotlinFiles(rootDir, fullPath, result);
    } else if (entry.endsWith(".kt")) {
      result.push(fullPath);
    }
  }
  return result;
}

function runGit(args, cwd) {
  return execFileSync("git", args, {
    cwd,
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"]
  });
}

function toPosix(filePath) {
  return filePath.split(sep).join("/");
}

export function parseGitNameStatus(output) {
  const changes = [];
  for (const raw of output.replace(/\r\n/g, "\n").split("\n")) {
    const line = raw.trim();
    if (!line) continue;
    const parts = line.split("\t");
    const status = parts[0];
    if (status.startsWith("R") || status.startsWith("C")) {
      changes.push({ status: status[0], oldPath: parts[1], newPath: parts[2] });
    } else if (status === "A" || status === "M") {
      changes.push({ status, oldPath: status === "A" ? null : parts[1], newPath: parts[1] });
    }
  }
  return changes;
}

function resolveBaseRef(cwd, explicitBase) {
  if (explicitBase) return explicitBase;
  for (const candidate of ["origin/refactor/architecture", "origin/main", "HEAD~1"]) {
    try {
      runGit(["rev-parse", "--verify", candidate], cwd);
      return candidate;
    } catch {
      // try next
    }
  }
  return null;
}

function readGitFileLineCount(cwd, ref, filePath) {
  try {
    const content = runGit(["show", `${ref}:${filePath}`], cwd);
    return countLines(content);
  } catch {
    return 0;
  }
}

export function runArchitectureCheck({ cwd = process.cwd(), baseRef = null } = {}) {
  const layerViolations = [];
  for (const relDir of LAYER_GUARD_DIRS) {
    const absDir = join(cwd, relDir);
    const files = walkKotlinFiles(absDir);
    for (const absFile of files) {
      const relPath = toPosix(relative(cwd, absFile));
      const content = readFileSync(absFile, "utf8");
      layerViolations.push(...scanLayerViolationsInText(relPath, content));
    }
  }

  const lineFailures = [];
  const lineNotes = [];
  const resolvedBase = resolveBaseRef(cwd, baseRef);
  let checkedCount = 0;

  if (resolvedBase) {
    const diffBase = runGit(["merge-base", resolvedBase, "HEAD"], cwd).trim();
    const diffOut = runGit(
      ["diff", "--name-status", "-M", diffBase, "--", "app/src/main"],
      cwd
    );
    const changes = parseGitNameStatus(diffOut).filter((c) => c.newPath.endsWith(".kt"));
    for (const change of changes) {
      const absNew = join(cwd, change.newPath);
      let headContent;
      try {
        headContent = readFileSync(absNew, "utf8");
      } catch {
        continue;
      }
      const baseLines = change.oldPath ? readGitFileLineCount(cwd, diffBase, change.oldPath) : 0;
      const headLines = countLines(headContent);
      const evaluation = evaluateLineCountRule({
        path: change.newPath,
        baseLines,
        headLines
      });
      checkedCount++;
      if (!evaluation.ok) {
        lineFailures.push(evaluation);
      } else if (evaluation.note) {
        lineNotes.push(evaluation.note);
      }
    }
  }

  return {
    resolvedBase,
    checkedCount,
    layerViolations,
    lineFailures,
    lineNotes,
    ok: layerViolations.length === 0 && lineFailures.length === 0
  };
}

function main() {
  const args = process.argv.slice(2);
  let baseRef = null;
  for (let i = 0; i < args.length; i++) {
    if (args[i] === "--base" && args[i + 1]) {
      baseRef = args[i + 1];
      i++;
    }
  }

  const report = runArchitectureCheck({ baseRef });
  console.log(`[Architecture Guard] 分层扫描目录: ${LAYER_GUARD_DIRS.join(", ")}`);
  console.log(`[Architecture Guard] 行数对比基准: ${report.resolvedBase ?? "无可用基准（已跳过增量行数比对）"}，本次核查 ${report.checkedCount} 个变更 Kotlin 文件`);

  for (const note of report.lineNotes) {
    console.log(`[INFO] ${note}`);
  }

  if (report.layerViolations.length > 0) {
    console.error("\n❌ 发现越层依赖违规（ui/ 与 viewmodel/ 禁止直接依赖 DAO 或 GeoMindDatabase）：");
    for (const v of report.layerViolations) {
      console.error(`  - ${v.filePath}:${v.lineNumber} [${v.ruleName}] ${v.snippet}`);
    }
  }

  if (report.lineFailures.length > 0) {
    console.error(`\n❌ 发现单文件超过 ${MAX_LINES} 行红线且较基准增长：`);
    for (const f of report.lineFailures) {
      console.error(`  - ${f.message}`);
    }
  }

  if (!report.ok) {
    console.error("\n请参考仓库根目录 AGENTS.md 调整分层或拆分文件后重新提交。");
    process.exit(1);
  }

  console.log("\n✅ 架构门禁检查全部通过（0 越层依赖，0 超限文件增长）。");
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
