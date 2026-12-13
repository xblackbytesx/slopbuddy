#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright (C) 2026 xblackbytesx
# Creates the release signing key (make keystore): keystore/release.jks,
# keystore/release.jks.base64 for the RELEASE_KEYSTORE_BASE64 secret, and the
# git-ignored keystore.properties that signs local `make release` builds.
# Never overwrites: every update must be signed with the same key.
set -euo pipefail
cd /src/slopbuddy

ks=keystore/release.jks
alias=slopbuddy
if [ -e "$ks" ]; then
    echo "$ks already exists; refusing to replace a release key." >&2
    echo "Installed copies only accept updates signed with it. Move it away first if you really mean to." >&2
    exit 1
fi

read -rsp "New keystore password (12+ characters): " pass; echo
read -rsp "Repeat it: " again; echo
[ "$pass" = "$again" ] || { echo "Passwords differ." >&2; exit 1; }
[ "${#pass}" -ge 12 ] || { echo "Use at least 12 characters." >&2; exit 1; }
export KS_PASS="$pass"

mkdir -p keystore
keytool -genkeypair -keystore "$ks" -storetype PKCS12 -alias "$alias" \
    -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=SlopBuddy Release" \
    -storepass:env KS_PASS -keypass:env KS_PASS 2>/dev/null
base64 -w0 "$ks" > "$ks.base64"
chmod 600 "$ks" "$ks.base64"
# apksigner's format (lowercase, no colons), as the release log prints it.
sha=$(keytool -list -v -keystore "$ks" -storepass:env KS_PASS | sed -n 's/^\s*SHA256: //p' | head -1 | tr -d ':' | tr 'A-F' 'a-f')

# Local signing, so `make release` gives the same signature as CI releases.
if [ ! -e keystore.properties ]; then
    umask 077
    printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=%s\nkeyPassword=%s\n' "$ks" "${pass//\\/\\\\}" "$alias" "${pass//\\/\\\\}" > keystore.properties
fi

owner="$(stat -c '%u:%g' . 2>/dev/null || echo '')"
[ -n "$owner" ] && chown -R "$owner" keystore keystore.properties

cat <<MSG

Created $ks (alias $alias) and keystore.properties (local signing; both
git-ignored). Back the keystore and its password up somewhere safe now:
losing them means everyone must uninstall to get updates.

GitHub > this repo > Settings > Secrets and variables > Actions:
  RELEASE_KEYSTORE_BASE64    contents of $ks.base64 (delete that file afterwards)
  RELEASE_KEYSTORE_PASSWORD  the password you just chose
  RELEASE_KEY_ALIAS          $alias
  RELEASE_KEY_PASSWORD       the same password

Certificate SHA-256 (release logs print the same; Obtainium pins it):
  $sha
MSG
