#!/usr/bin/env bash
# Downloads the plugins the build is made of, and tries again when a repository does not answer.
#
# Over two days, 3 of the 10 jobs that ran in us-west-2 could not get a plugin that was there all along, and
# none of the 49 that ran elsewhere. Gradle asks three times within seconds and then says the plugin does not
# exist, whatever the repository answered. The waits here are longer than that. Only the download is tried
# again: the build and its tests run once, in the steps after this one.
#
# Usage: fetch-plugins.sh [arguments for Gradle, such as -p example-android]
set -euo pipefail

for attempt in 1 2 3; do
  ./gradlew help --quiet --no-daemon "$@" > /dev/null && exit 0
  echo "attempt $attempt did not get the plugins" >&2
  [ "$attempt" = 3 ] || sleep $((attempt * 20))
done
echo "::error::the plugins of the build could not be fetched in three attempts"
exit 1
