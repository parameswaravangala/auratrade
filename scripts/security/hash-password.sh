#!/usr/bin/env bash
# Prints a BCrypt hash for AURATRADE_OWNER_PASSWORD_HASH (docs/runbooks/sign-in.md). Git Bash or
# any POSIX shell; needs Java and one earlier Maven build (for spring-security-crypto in ~/.m2).
# The password is read without echo and never written anywhere.
set -euo pipefail
cd "$(dirname "$0")/../.."
jar=$(ls "$HOME"/.m2/repository/org/springframework/security/spring-security-crypto/*/spring-security-crypto-*.jar 2>/dev/null | sort -V | tail -1 || true)
if [ -z "$jar" ]; then
  echo "spring-security-crypto not found in ~/.m2: run ./mvnw -q -DskipTests package once." >&2
  exit 1
fi
if command -v cygpath >/dev/null 2>&1; then jar=$(cygpath -w "$jar"); fi
read -rs -p "New owner password (at least 12 characters): " pw; echo >&2
read -rs -p "Again: " again; echo >&2
if [ "$pw" != "$again" ]; then echo "The two passwords differ." >&2; exit 1; fi
printf '%s\n' "$pw" | java -cp "$jar" scripts/security/HashPassword.java
