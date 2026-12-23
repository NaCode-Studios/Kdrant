#!/usr/bin/env bash
# Puts the API reference of every released minor into one site: build-docs-site.sh <sets> <site>
#
# <sets> holds one directory per release, named after its tag, with the HTML Dokka wrote for it. The site gets
# a directory per minor (2.3/), the newest again as latest/, a front page, and on every page the selector in
# docs/site/versions.js. BASE is the path the site is served under.
set -euo pipefail

SETS="$1"; SITE="$2"; BASE="${BASE:-/Kdrant/}"
HERE="$(cd "$(dirname "$0")/../.." && pwd)"
rm -rf "$SITE"; mkdir -p "$SITE"

# Newest first, and only the last patch of each minor.
TAGS="$(find "$SETS" -mindepth 1 -maxdepth 1 -type d -name 'v*' -exec basename {} \; \
  | sort -t. -k1.2,1rn -k2,2rn -k3,3rn | awk -F. '!seen[$1 "." $2]++')"
[ -n "$TAGS" ] || { echo "::error::no reference under $SETS"; exit 1; }
NEWEST="$(head -n 1 <<< "$TAGS")"

# Every page finds the selector by its own depth, so the site works under any path.
add_selector() {
  local set="$1" extra="$2" depth up
  for depth in 1 2 3 4 5 6 7 8; do
    up="$(printf '../%.0s' $(seq 1 "$depth"))"
    find "$set" -mindepth "$depth" -maxdepth "$depth" -name '*.html' ! -name navigation.html -print0 \
      | UP="$up" EXTRA="$extra" xargs -0 perl -pi -e \
        's|</head>|$ENV{EXTRA}<link rel="stylesheet" href="$ENV{UP}versions.css"><script src="$ENV{UP}versions.js" defer></script></head>|'
  done
}

LIST=""; OLDER=""
for tag in $TAGS; do
  version="${tag#v}"; minor="${version%.*}"
  [ -f "$SETS/$tag/index.html" ] || { echo "::error::$tag has no index.html"; exit 1; }
  if [ "$tag" = "$NEWEST" ]; then
    cp -R "$SETS/$tag" "$SITE/latest"
    add_selector "$SITE/latest" ""
  else
    OLDER+="    <li><a href=\"$minor/\">$version</a></li>"$'\n'
  fi
  # Only latest/ is for search engines: nobody looking for a function wants the page from three versions ago.
  cp -R "$SETS/$tag" "$SITE/$minor"
  add_selector "$SITE/$minor" '<meta name="robots" content="noindex">'
  LIST+="${LIST:+,}{\"version\":\"$version\",\"path\":\"$minor\"}"
done
echo "[$LIST]" > "$SITE/versions.json"

cp "$HERE"/docs/site/versions.{js,css} "$HERE"/docs/brand/kdrant-{tokens.css,favicon.svg,lockup-dark.svg} "$SITE/"
for page in index.html 404.html; do
  VERSION="${NEWEST#v}" TAG="$NEWEST" OLDER="${OLDER%$'\n'}" BASE="$BASE" \
    README="https://github.com/NaCode-Studios/Kdrant/blob/$NEWEST/README.md" \
    perl -pe 's/@(VERSION|TAG|OLDER|BASE|README)@/$ENV{$1}/g' "$HERE/docs/site/$page" > "$SITE/$page"
done
# Pages would run the site through Jekyll otherwise, which drops every directory that starts with an underscore.
touch "$SITE/.nojekyll"
echo "$(wc -w <<< "$TAGS" | tr -d ' ') versions, newest ${NEWEST#v}, $(du -sh "$SITE" | cut -f1)"
