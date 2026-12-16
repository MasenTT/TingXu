#!/bin/bash
set -eu
cd "$(dirname "$0")/../.."
mkdir -p build/device/assets
cp tests/zh.wav build/device/assets/mandarin.wav
ffmpeg -y -v error -i tests/zh.wav -ar 48000 -ac 1 -codec:a libmp3lame -b:a 32k build/device/assets/mono.mp3
ffmpeg -y -v error -i tests/zh.wav -filter_complex '[0:a]asplit=2[a][b];[a]apad=pad_dur=6.1[l];[b]adelay=6100[r];[l][r]amerge=inputs=2[out]' -map '[out]' -ar 16000 -ac 2 -c:a aac -b:a 96k build/device/assets/stereo.m4a
cp "$1" build/device/assets/group.wav
