#!/usr/bin/env bash
# Asks for the Discord settings and writes .env (readable only by you). Run inside Ubuntu: bash configure.sh
set -e
cd "$(dirname "$0")"
read -r -s -p "Discord bot token (입력 내용은 화면에 표시되지 않음): " token; echo
read -r -p "내 Discord 사용자 ID: " user
read -r -p "채널 ID (비워두면 모든 채널 + DM): " channel
umask 077
{
  echo "DISCORD_TOKEN=$token"
  echo "ALLOWED_USER_ID=$user"
  echo "CHANNEL_ID=$channel"
} > .env
chmod 600 .env
echo ".env 저장 완료. 실행: npm start"
