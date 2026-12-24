#!/usr/bin/env bash
# Compares the newest Qdrant release with the pin, and keeps one issue that says what lies between them.
#
#   qdrant-watch.sh             the newest release, as the schedule runs it
#   qdrant-watch.sh 1.18.3      a version of your choosing, which is how a failing contract is seen on purpose
#
# DRY_RUN=1 prints the issue instead of writing it.
#
# One issue and not one per release. Five were open at once in December 2026, for five versions one pull
# request took together, and four of them had only ever said that a later one existed.
set -euo pipefail

REPO=qdrant/qdrant
MARK="is out and this client is pinned to"
PINNED=$(sed -n 's/^qdrantVersion=//p' gradle.properties | tr -d '[:space:]')
[ -n "$PINNED" ] || { echo "::error::gradle.properties has no qdrantVersion, so there is nothing to compare"; exit 1; }
VERSION=${1:-}
[ -n "$VERSION" ] || VERSION=$(gh api "repos/$REPO/releases/latest" --jq .tag_name)
VERSION=${VERSION#v}

newest() { printf '%s\n' "$@" | sort -V | tail -1; }

if [ -z "${1:-}" ] && [ "$(newest "$PINNED" "$VERSION")" = "$PINNED" ]; then
  echo "Kdrant is pinned to $PINNED and Qdrant's newest release is $VERSION. Nothing to do."
  exit 0
fi

# The contract over REST, which is the engine most applications run and the one that reaches every
# operation. The pull request that moves the pin runs both.
REPORT=kdrant-transport-rest/build/reports/qdrant-matrix.md
WORK=$(mktemp -d)
rm -f "$REPORT"
KDRANT_QDRANT_VERSIONS="v$VERSION" ./gradlew :kdrant-transport-rest:jvmTest --rerun \
  --tests '*QdrantVersionMatrix*' --console=plain > "$WORK/contract.log" 2>&1 || true

# What the release notes say a client may have to answer for. A fix or a speed-up reaches the users of a
# client without a change to the client; a new field, a deprecated one or a changed default does not.
released_since_pin() {
  local tag url
  gh api "repos/$REPO/releases?per_page=100" --jq '.[] | select(.draft or .prerelease | not) | [.tag_name, .html_url] | @tsv' |
    sort -Vr | while IFS=$'\t' read -r tag url; do
      [ "$(newest "$PINNED" "${tag#v}")" = "$PINNED" ] && break
      printf '### [%s](%s)\n\n' "${tag#v}" "$url"
      gh api "repos/$REPO/releases/tags/$tag" --jq .body | tr -d '\r' | awk '
        /^#/ { on = 0 }
        /^#+ *(Features|Deprecations|Upgrade)/ { on = 1; seen = 1; sub(/^#+ */, ""); print "#### " $0; next }
        on { print }
        END { if (!seen) print "No features, deprecations or upgrade notes listed.\n" }'
    done
}

write_body() {
  echo "Qdrant **$VERSION** is out, and \`gradle.properties\` pins this client to \`$PINNED\`."
  echo
  echo "## The client contract against $VERSION"
  echo
  if [ ! -s "$REPORT" ]; then
    echo "It did not run. The end of its log:"
    echo
    echo '```'
    tail -20 "$WORK/contract.log"
    echo '```'
  else
    local passed failing
    passed=$(sed -n 's/^| \*\*Behaviours that pass\*\* | \*\*\(.*\)\*\* |$/\1/p' "$REPORT")
    failing=$(sed -n 's/^| \(.*\) | no |$/- \1/p' "$REPORT")
    echo "$passed behaviours pass over REST."
    if [ -n "$failing" ]; then printf '\nThese do not:\n\n%s\n' "$failing"; fi
  fi
  echo
  local notes
  notes=$(released_since_pin)
  if [ -n "$notes" ]; then printf '## Released since %s\n\n%s\n\n' "$PINNED" "$notes"; fi
  echo "## Moving the pin"
  echo
  echo "Raise \`qdrantVersion\` in \`gradle.properties\` and run \`./gradlew refreshVendoredQdrant\`, which"
  echo "rewrites the protobuf definitions and the OpenAPI document together. \`verifyQdrantPin\` then names"
  echo "every other place that disagrees, and the coverage tests name everything Qdrant has added that this"
  echo "client neither covers nor lists as left out."
}
write_body > "$WORK/body.md"
TITLE="Qdrant $VERSION $MARK $PINNED"

if [ -n "${DRY_RUN:-}" ]; then
  echo "$TITLE"; echo; cat "$WORK/body.md"
  exit 0
fi

# Only an issue this workflow opened. Anybody can open one with the same title on a public repository, and
# its author could go on editing what is written there in this repository's name.
ISSUE=$(gh issue list --state open --app github-actions --search "in:title \"$MARK\"" --json number,title \
  --jq "[.[] | select(.title | contains(\"$MARK\"))][0].number // empty")
if [ -n "$ISSUE" ]; then
  gh issue edit "$ISSUE" --title "$TITLE" --body-file "$WORK/body.md"
else
  gh issue create --title "$TITLE" --body-file "$WORK/body.md"
fi
