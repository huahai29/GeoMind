import test from "node:test";
import assert from "node:assert/strict";
import {
  countLines,
  evaluateLineCountRule,
  parseGitNameStatus,
  scanLayerViolationsInText
} from "./check-architecture.mjs";

test("新建超过 500 行的 Kotlin 文件会被拦住", () => {
  const res = evaluateLineCountRule({ path: "app/src/main/NewScreen.kt", baseLines: 0, headLines: 510 });
  assert.equal(res.ok, false);
  assert.match(res.message, /0 -> 510 行/);
});

test("已有文件从 490 行涨到 510 行会被拦住", () => {
  const res = evaluateLineCountRule({ path: "app/src/main/Foo.kt", baseLines: 490, headLines: 510 });
  assert.equal(res.ok, false);
  assert.match(res.message, /490 -> 510 行/);
});

test("历史大文件从 800 行涨到 801 行会被拦住", () => {
  const res = evaluateLineCountRule({ path: "app/src/main/AmapRouteMapCard.kt", baseLines: 800, headLines: 801 });
  assert.equal(res.ok, false);
  assert.match(res.message, /800 -> 801 行/);
});

test("历史大文件从 800 行缩到 750 行或保持 800 行允许通过", () => {
  const shrink = evaluateLineCountRule({ path: "app/src/main/AmapRouteMapCard.kt", baseLines: 800, headLines: 750 });
  assert.equal(shrink.ok, true);
  assert.ok(shrink.note);

  const same = evaluateLineCountRule({ path: "app/src/main/AmapRouteMapCard.kt", baseLines: 800, headLines: 800 });
  assert.equal(same.ok, true);
});

test("不超过 500 行的正常增长允许通过", () => {
  const res = evaluateLineCountRule({ path: "app/src/main/TaskCard.kt", baseLines: 120, headLines: 380 });
  assert.equal(res.ok, true);
  assert.equal(res.note, null);
});

test("正确识别 ui/ 与 viewmodel/ 中的 DAO 与 GeoMindDatabase 越层引用并忽略注释", () => {
  const sample = [
    "package com.geomind.app.ui",
    "// 禁止直接 import com.geomind.app.data.dao.TaskDao",
    "/* GeoMindDatabase 仅允许在 data/domain 层使用 */",
    "import com.geomind.app.data.dao.TaskDao",
    "import com.geomind.app.data.entity.TaskEntity",
    "fun bad() { val db = GeoMindDatabase.getInstance(ctx) }"
  ].join("\n");

  const violations = scanLayerViolationsInText("app/src/main/java/com/geomind/app/ui/Bad.kt", sample);
  assert.equal(violations.length, 2);
  assert.equal(violations[0].lineNumber, 4);
  assert.equal(violations[1].lineNumber, 6);
});

test("正确解析 git diff --name-status 中的新增、修改与改名", () => {
  const parsed = parseGitNameStatus(
    "A\tapp/src/main/A.kt\nM\tapp/src/main/B.kt\nR095\tapp/src/main/Old.kt\tapp/src/main/New.kt\nD\tapp/src/main/Gone.kt\n"
  );
  assert.deepEqual(parsed, [
    { status: "A", oldPath: null, newPath: "app/src/main/A.kt" },
    { status: "M", oldPath: "app/src/main/B.kt", newPath: "app/src/main/B.kt" },
    { status: "R", oldPath: "app/src/main/Old.kt", newPath: "app/src/main/New.kt" }
  ]);
  assert.equal(countLines("a\nb\nc\n"), 3);
  assert.equal(countLines(""), 0);
});
