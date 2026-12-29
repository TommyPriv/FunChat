# FunChat

A standalone Paper chat plugin for FunSMP with configurable MiniMessage formatting, moderation, private messages, SocialSpy and UUID-based ignore lists.

## Requirements

- Paper 26.4.1
- Java 25
- Maven 3.9+
- Optional: Geyser/Floodgate (no direct dependency required)

## Installation

1. Build with `mvn -B clean verify`.
2. Copy `target/FunChat.jar` into the server's `plugins` directory.
3. Restart the server and edit `plugins/FunChat/config.yml` and `messages.yml`.

SQLite data is stored in `plugins/FunChat/data.db`.

## Features

- MiniMessage chat format; no built-in ranks or LuckPerms dependency.
- Configurable word/link/advertising filters, caps and duplicate spam protection.
- Global mute, clear, slowmode and optional local chat.
- Private messages, replies, SocialSpy and persistent ignore lists.
- UUID-based storage; compatible with Java and Bedrock players through Bukkit's player identity.

## Commands

| Command | Description |
|---|---|
| `/chat clear` | Clear chat |
| `/chat mute` / `/chat unmute` | Toggle global chat |
| `/chat slowmode <seconds>` | Set global slowmode |
| `/chat reload` | Reload configuration and messages |
| `/msg <player> <message>` | Send a private message (`/tell`) |
| `/reply <message>` | Reply (`/r`) |
| `/ignore <player>`, `/unignore <player>` | Manage ignored players |
| `/ignorelist` | List ignored players |
| `/socialspy` | Toggle SocialSpy |

## Permissions

- `funchat.use`, `funchat.color`, `funchat.format`
- `funchat.private`, `funchat.ignore`, `funchat.socialspy`
- `funchat.admin`, `funchat.admin.clear`, `funchat.admin.mute`, `funchat.admin.reload`

## Configuration

All chat rules and formatting are in `config.yml`; translatable MiniMessage strings and the exact FunChat prefix are in `messages.yml`. No ranks or rank management are included.

## Build

```bash
mvn -B clean verify
```

The shaded output is `target/FunChat.jar`. GitHub Actions builds on pushes to `main`/ `develop`, pull requests to `main`, and manual dispatch.
