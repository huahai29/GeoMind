import { createHash } from 'node:crypto';
import { appendFileSync, copyFileSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const apkDirectory = 'app/build/outputs/apk/debug';
const metadata = JSON.parse(readFileSync(join(apkDirectory, 'output-metadata.json'), 'utf8'));
const [apk] = metadata.elements;
if (metadata.elements.length !== 1 || apk.outputFile !== 'app-debug.apk' ||
    typeof apk.versionName !== 'string' || !apk.versionName || !Number.isInteger(apk.versionCode)) {
  throw new Error('Expected a single app-debug.apk with Android version metadata.');
}

const {
  GITHUB_REF_NAME: branch,
  GITHUB_SHA: commit,
  GITHUB_EVENT_NAME: event,
  GITHUB_RUN_ID: runId,
  GITHUB_RUN_ATTEMPT: runAttempt,
  GITHUB_SERVER_URL: server,
  GITHUB_REPOSITORY: repository,
  GITHUB_OUTPUT: actionsOutput,
  GITHUB_STEP_SUMMARY: summary,
  APK_SIGNING_SHA1: signingSha1,
} = process.env;

const channels = new Map([
  ['refactor/architecture', 'test'],
  ['develop', 'test'],
  ['main', 'acceptance'],
]);
const channel = channels.get(branch) ?? 'preview';
const safeName = (value) => value.replace(/[^A-Za-z0-9._]+/g, '-').slice(0, 48).replace(/^-|-$/g, '') || 'unnamed';
const builtAtUtc = new Date().toISOString();
const timestamp = builtAtUtc.slice(0, 19).replace(/[-:]/g, '') + 'Z';
const artifactName = [
  'GeoMind', channel, safeName(branch), `v${safeName(apk.versionName)}`,
  commit.slice(0, 8), timestamp, `r${runId}.${runAttempt}`,
].join('-');
const apkName = `${artifactName}.apk`;
const sourceApk = join(apkDirectory, apk.outputFile);
const runUrl = `${server}/${repository}/actions/runs/${runId}`;
const buildInfo = {
  channel,
  branch,
  commit,
  builtAtUtc,
  applicationId: metadata.applicationId,
  versionName: apk.versionName,
  versionCode: apk.versionCode,
  apkName,
  apkSha256: createHash('sha256').update(readFileSync(sourceApk)).digest('hex'),
  signingSha1,
  event,
  runUrl,
  runAttempt: Number(runAttempt),
};

const outputDirectory = 'dist/apk';
mkdirSync(outputDirectory, { recursive: true });
copyFileSync(sourceApk, join(outputDirectory, apkName));
writeFileSync(join(outputDirectory, 'build-info.json'), JSON.stringify(buildInfo, null, 2) + '\n');
appendFileSync(actionsOutput, `artifact_name=${artifactName}\n`);
appendFileSync(summary, [
  '', '### APK build information', '',
  `- Artifact \`${artifactName}\``,
  `- Commit \`${commit}\``,
  `- Android version \`${safeName(apk.versionName)}\` (${apk.versionCode})`,
  `- Built at \`${builtAtUtc}\``,
  `- APK SHA-256 \`${buildInfo.apkSha256}\``,
  '',
].join('\n'));
