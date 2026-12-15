#!/data/data/com.termux/files/usr/bin/bash
# Run from Termux (not inside Ubuntu): keeps the phone awake and starts the bot, restarting it if it crashes.
termux-wake-lock
while true; do
  proot-distro login ubuntu -- bash -lc 'cd /root/phone-agent-bot && npm start'
  echo "bot exited ($?), restarting in 10s… (Ctrl+C twice to quit)"
  sleep 10
done
