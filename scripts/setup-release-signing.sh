#!/usr/bin/env bash
# One-time setup for signed GitHub releases (see docs/RELEASES.md).
#
#   1. Creates the release signing key (~/pglogbook-release.jks) with a random password,
#      or reuses it if it already exists.
#   2. Keeps the password in your macOS Keychain (item "pglogbook-release-keystore").
#   3. Stores the key, its password and the Supabase settings as GitHub Actions secrets.
#   4. Adds the key to android/local.properties so local release builds are signed the same way.
#
# Run from anywhere:  bash scripts/setup-release-signing.sh
# Safe to run again: it reuses the existing key and simply refreshes the secrets.
set -euo pipefail

REPO="${REPO:-ravishu5/PGLogbook}"
KEYSTORE="${KEYSTORE:-$HOME/pglogbook-release.jks}"
ALIAS="pglogbook"
KEYCHAIN_SERVICE="pglogbook-release-keystore"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
LOCAL_PROPS="$ROOT/android/local.properties"

for tool in keytool gh openssl security base64; do
  command -v "$tool" >/dev/null || { echo "Missing tool: $tool" >&2; exit 1; }
done
gh auth status >/dev/null 2>&1 || { echo "Sign in to GitHub first: gh auth login" >&2; exit 1; }

# ---------------------------------------------------------------- 1. key
if [[ -f "$KEYSTORE" ]]; then
  echo "Reusing existing key: $KEYSTORE"
  if ! RELEASE_PASS="$(security find-generic-password -s "$KEYCHAIN_SERVICE" -a "$ALIAS" -w 2>/dev/null)"; then
    read -rsp "Password for $KEYSTORE: " RELEASE_PASS; echo
  fi
else
  RELEASE_PASS="$(openssl rand -base64 48 | tr -d '/+=\n' | cut -c1-32)"
  export RELEASE_PASS
  keytool -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 -alias "$ALIAS" \
    -keyalg RSA -keysize 4096 -validity 10000 \
    -storepass:env RELEASE_PASS -keypass:env RELEASE_PASS \
    -dname "CN=MD Pediatrics PG Logbook, OU=Department of Pediatrics" >/dev/null 2>&1
  chmod 600 "$KEYSTORE"
  echo "Created release key: $KEYSTORE"
fi
export RELEASE_PASS
keytool -list -keystore "$KEYSTORE" -storepass:env RELEASE_PASS -alias "$ALIAS" >/dev/null 2>&1 \
  || { echo "The password does not open $KEYSTORE" >&2; exit 1; }

# ---------------------------------------------------------------- 2. keychain
security add-generic-password -U -s "$KEYCHAIN_SERVICE" -a "$ALIAS" -l "PG Logbook release keystore" -w "$RELEASE_PASS"
echo "Password saved in Keychain as \"$KEYCHAIN_SERVICE\"."

# ---------------------------------------------------------------- 3. GitHub secrets
base64 -i "$KEYSTORE" | tr -d '\n' | gh secret set RELEASE_KEYSTORE_BASE64 -R "$REPO" >/dev/null
printf '%s' "$RELEASE_PASS" | gh secret set RELEASE_STORE_PASSWORD -R "$REPO" >/dev/null
printf '%s' "$RELEASE_PASS" | gh secret set RELEASE_KEY_PASSWORD -R "$REPO" >/dev/null
gh secret set RELEASE_KEY_ALIAS -R "$REPO" --body "$ALIAS" >/dev/null
echo "Signing secrets stored in GitHub ($REPO)."

prop() { [[ -f "$LOCAL_PROPS" ]] && sed -n "s/^$1=//p" "$LOCAL_PROPS" | tail -1 | tr -d '\r' || true; }
supabase_url="$(prop SUPABASE_URL)"
supabase_key="$(prop SUPABASE_ANON_KEY)"
if [[ -n "$supabase_url" && -n "$supabase_key" ]]; then
  printf '%s' "$supabase_url" | gh secret set SUPABASE_URL -R "$REPO" >/dev/null
  printf '%s' "$supabase_key" | gh secret set SUPABASE_ANON_KEY -R "$REPO" >/dev/null
  echo "Supabase settings stored in GitHub (from android/local.properties)."
else
  echo "WARNING: SUPABASE_URL / SUPABASE_ANON_KEY not found in android/local.properties;"
  echo "         releases will contain only the demo APK until you add them as secrets."
fi
google_id="$(prop GOOGLE_CLIENT_ID)"
if [[ -n "$google_id" ]]; then
  printf '%s' "$google_id" | gh secret set GOOGLE_CLIENT_ID -R "$REPO" >/dev/null
  echo "Gmail client ID stored in GitHub."
fi

# ---------------------------------------------------------------- 4. local builds
touch "$LOCAL_PROPS"
tmp="$(mktemp)"
grep -vE '^RELEASE_(STORE_FILE|STORE_PASSWORD|KEY_ALIAS|KEY_PASSWORD)=' "$LOCAL_PROPS" > "$tmp" || true
{
  cat "$tmp"
  echo "RELEASE_STORE_FILE=$KEYSTORE"
  echo "RELEASE_STORE_PASSWORD=$RELEASE_PASS"
  echo "RELEASE_KEY_ALIAS=$ALIAS"
  echo "RELEASE_KEY_PASSWORD=$RELEASE_PASS"
} > "$LOCAL_PROPS"
rm -f "$tmp"
chmod 600 "$LOCAL_PROPS"
echo "android/local.properties updated for signed local release builds (file is git-ignored)."

cat <<EOF

Done. Secrets now in GitHub:
$(gh secret list -R "$REPO" | awk '{print "  - " $1}')

IMPORTANT: back up BOTH of these somewhere safe (e.g. your password manager), because losing
either one means installed apps can never be updated again:
  - the key file: $KEYSTORE
  - its password: Keychain item "$KEYCHAIN_SERVICE"
    (show it with: security find-generic-password -s $KEYCHAIN_SERVICE -w)

Next: GitHub > Actions > "Release APK" > Run workflow.
EOF
