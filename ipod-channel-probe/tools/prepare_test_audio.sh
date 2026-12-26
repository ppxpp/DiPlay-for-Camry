#!/bin/sh
# 下载并转换为 iPod 通道测试用的裸 PCM（44.1k / 16bit / 立体声）
# 用法: sh prepare_test_audio.sh [输出路径]
set -e
URL="https://api.food1.sziit.top/ugc/file/music/2026011615301200/weiyi_dengziqi.mp3"
OUT="${1:-/tmp/weiyi_dengziqi_44100.raw}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
echo "downloading..."
curl -sL --max-time 180 "$URL" -o "$TMP/song.mp3"
ls -la "$TMP/song.mp3"
echo "converting to raw pcm 44100/2ch/s16le..."
ffmpeg -y -v error -i "$TMP/song.mp3" -f s16le -acodec pcm_s16le -ar 44100 -ac 2 "$OUT"
ls -la "$OUT"
echo "done: $OUT"
