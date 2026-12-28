#!/usr/bin/env node
// Set one existing release snapshot as the channel's current (delivered) version.
// Mirrors the admin "设为当前版本" action: demotes the previous snapshot, marks the
// target enabled+published, moves latest.json and rebuilds the derived objects.
import { parseArgs } from "node:util";
import { pathToFileURL } from "node:url";
import { GetObjectCommand, PutObjectCommand, S3Client } from "@aws-sdk/client-s3";
import { rebuildDerived } from "./derived.mjs";

const SLUG = /^[a-z0-9][a-z0-9-]{0,63}$/;
const RELEASE_KEY = /^[^\u0000-\u001f\u007f/\\]{1,200}$/;

function releaseKeyOf(manifest) {
  return manifest.versionName ?? manifest.version;
}

async function getJson(client, bucket, key) {
  try {
    const response = await client.send(new GetObjectCommand({ Bucket: bucket, Key: key }));
    return JSON.parse(await response.Body.transformToString());
  } catch (error) {
    if (error?.name === "NoSuchKey" || error?.$metadata?.httpStatusCode === 404) return null;
    throw error;
  }
}

async function putJson(client, bucket, key, value) {
  await client.send(new PutObjectCommand({
    Bucket: bucket,
    Key: key,
    Body: Buffer.from(`${JSON.stringify(value, null, 2)}\n`, "utf8"),
    ContentType: "application/json; charset=utf-8",
    CacheControl: "no-store",
  }));
}

export async function promoteRelease({ client, metaBucket, appId, platform, channel, releaseKey }) {
  const prefix = `apps/${appId}/${platform}/${channel}`;
  const snapshotKey = `${prefix}/releases/${releaseKey}.json`;
  const latestKey = `${prefix}/latest.json`;

  const target = await getJson(client, metaBucket, snapshotKey);
  if (!target) throw new Error(`release snapshot not found: ${snapshotKey}`);

  const previous = await getJson(client, metaBucket, latestKey);
  if (previous && releaseKeyOf(previous) !== releaseKey) {
    const previousKey = `${prefix}/releases/${releaseKeyOf(previous)}.json`;
    const previousSnapshot = await getJson(client, metaBucket, previousKey);
    if (previousSnapshot) {
      await putJson(client, metaBucket, previousKey, {
        ...previousSnapshot,
        management: {
          ...(previousSnapshot.management ?? { enabled: false, mode: "all", notes: "" }),
          enabled: false,
        },
      });
    }
  }

  const delivered = {
    ...target,
    management: {
      ...(target.management ?? { enabled: false, mode: "all", notes: "" }),
      enabled: true,
      published: true,
    },
  };
  await putJson(client, metaBucket, snapshotKey, delivered);
  await putJson(client, metaBucket, latestKey, delivered);
  await rebuildDerived({ client, metaBucket, appId, platform, channel });
  return { releaseKey, previousReleaseKey: previous ? releaseKeyOf(previous) : null };
}

function fail(message) {
  console.error(`error: ${message}`);
  process.exit(1);
}

function requireValue(name, value) {
  if (!value || value.trim() === "") fail(`${name} is required`);
  return value.trim();
}

async function main() {
  const { values } = parseArgs({
    options: {
      app: { type: "string", default: "diplay" },
      platform: { type: "string", default: "android" },
      channel: { type: "string" },
      "release-key": { type: "string" },
      "meta-bucket": { type: "string" },
      "account-id": { type: "string" },
      help: { type: "boolean", short: "h", default: false },
    },
  });

  if (values.help) {
    console.log(`
Promote an existing release snapshot to the channel's current version.

Required:
  --channel <name>         Update channel, for example alpha
  --release-key <key>      Release snapshot key (versionName), for example 0.6.7-alpha.01

Optional:
  --app <id>               Default: diplay
  --platform <name>        Default: android
  --meta-bucket <name>     Default: R2_META_BUCKET
  --account-id <id>        Default: R2_ACCOUNT_ID

Credentials:
  R2_ACCESS_KEY_ID, R2_SECRET_ACCESS_KEY

Writes:
  apps/{app}/{platform}/{channel}/releases/{release-key}.json
  apps/{app}/{platform}/{channel}/latest.json
  derived objects rebuilt for the channel
`);
    process.exit(0);
  }

  const app = requireValue("--app", values.app);
  const platform = requireValue("--platform", values.platform);
  const channel = requireValue("--channel", values.channel);
  const releaseKey = requireValue("--release-key", values["release-key"]);
  for (const [name, value] of [
    ["app", app],
    ["platform", platform],
    ["channel", channel],
  ]) {
    if (!SLUG.test(value)) fail(`invalid ${name}: ${value}`);
  }
  if (!RELEASE_KEY.test(releaseKey) || releaseKey === "." || releaseKey === "..") {
    fail(`invalid --release-key: ${releaseKey}`);
  }

  const accountId = requireValue(
    "--account-id or R2_ACCOUNT_ID",
    values["account-id"] ?? process.env.R2_ACCOUNT_ID,
  );
  const metaBucket = requireValue("--meta-bucket or R2_META_BUCKET", values["meta-bucket"] ?? process.env.R2_META_BUCKET);
  const accessKeyId = requireValue("R2_ACCESS_KEY_ID", process.env.R2_ACCESS_KEY_ID);
  const secretAccessKey = requireValue("R2_SECRET_ACCESS_KEY", process.env.R2_SECRET_ACCESS_KEY);

  const client = new S3Client({
    region: "auto",
    endpoint: `https://${accountId}.r2.cloudflarestorage.com`,
    credentials: { accessKeyId, secretAccessKey },
    requestChecksumCalculation: "WHEN_REQUIRED",
    responseChecksumValidation: "WHEN_REQUIRED",
  });

  try {
    const result = await promoteRelease({
      client,
      metaBucket,
      appId: app,
      platform,
      channel,
      releaseKey,
    });
    console.log(`Promoted ${app}/${platform}/${channel} -> ${result.releaseKey}`);
  } catch (error) {
    fail(error instanceof Error ? error.message : String(error));
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main();
}
