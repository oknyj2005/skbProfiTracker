#!/usr/bin/env bash
# Copies the freshly built jar into the client's mods folder.
#
# The Fabric client keeps an open handle on the jar it booted from, so replacing the file
# while it runs makes the next lazily loaded class fail with "invalid LOC header" and kicks
# the player off the server. This script therefore waits for the client to exit first, then
# swaps the jar and verifies the archive.

set -u

REPO="$(cd "$(dirname "$0")/.." && pwd)"
DEST="/d/pcl/.minecraft/versions/skb-main2/mods"
WAIT_SECONDS="${WAIT_SECONDS:-7200}"   # how long to wait for the client to close
POLL_SECONDS=5

client_running() {
    # Gradle, Kotlin and IntelliJ build processes can linger after building.
    # Treat other Java processes, including those we cannot inspect, as potential clients.
    powershell.exe -NoProfile -NonInteractive -Command '
        $filter = "Name = {0}java.exe{0} OR Name = {0}javaw.exe{0}" -f [char]39
        $daemons = "(?:^|\s)(?:org\.gradle\.launcher\.daemon\.bootstrap\.GradleDaemon|org\.jetbrains\.kotlin\.daemon\.KotlinCompileDaemon)(?:\s|$)"
        $intellijBuild = "(?:^|\s)org\.jetbrains\.jps\.cmdline\.Launcher\s+.*\s+org\.jetbrains\.jps\.cmdline\.BuildMain(?:\s|$)"
        try {
            $processes = Get-CimInstance Win32_Process -Filter $filter -ErrorAction Stop
            if ($processes | Where-Object { $_.CommandLine -notmatch $daemons -and $_.CommandLine -notmatch $intellijBuild }) { exit 0 }
            exit 3
        } catch { exit 0 }
    ' >/dev/null 2>&1
    [ "$?" -ne 3 ]
}

# Pass the version from -Pmod.version to deploy a dev build.
version="${1:-$(sed -n 's/^mod\.version=//p' "$REPO/gradle.properties" | tr -d '\r')}"
jar="$REPO/build/versions/skbProfiTracker-$version+26.2-fabric.jar"
if [ "$#" -eq 0 ] && [ ! -f "$jar" ]; then
    jar=$(ls -t "$REPO"/build/versions/skbProfiTracker-*+26.2-fabric.jar 2>/dev/null | head -n 1)
fi
if [ ! -f "$jar" ]; then
    echo "no build output for $version in $REPO/build/versions" >&2
    exit 1
fi

name=$(basename "$jar")
case "$name" in
    *+26.2-fabric.jar) ;;
    *)
        echo "refusing to deploy non-26.2 build: $name" >&2
        exit 6
        ;;
esac

# Refuse to install a build whose decision table fails: a successful compile only proves the
# Kotlin is valid, not that the scanner still classifies sack moves correctly.
bash "$REPO/tools/sim/run.sh" >/dev/null || {
    echo "sim checks failed, keeping the previous jar in place" >&2
    exit 4
}
# A failed compile leaves the previous jar in place, and copying it again silently "succeeds".
# Refuse when any source file is newer than the jar we are about to install.
newest_src=$(find "$REPO/src" -type f \( -name '*.kt' -o -name '*.java' \) -newer "$jar" -print -quit)
if [ -n "$newest_src" ]; then
    echo "stale build: $newest_src is newer than $(basename "$jar"). Run the build first." >&2
    exit 5
fi

waited=0
while client_running; do
    if [ "$waited" -ge "$WAIT_SECONDS" ]; then
        echo "client still running after ${WAIT_SECONDS}s, giving up" >&2
        exit 2
    fi
    sleep "$POLL_SECONDS"
    waited=$((waited + POLL_SECONDS))
done

staged=$(mktemp "$DEST/.${name}.XXXXXXXX.tmp") || exit 3
trap 'rm -f -- "$staged"' EXIT
cp "$jar" "$staged" || exit 3
verified=$(python - "$jar" "$staged" <<'PY'
import hashlib, sys, zipfile
from pathlib import Path

source, staged = map(Path, sys.argv[1:])
digest = hashlib.sha256(staged.read_bytes()).hexdigest()
if digest != hashlib.sha256(source.read_bytes()).hexdigest():
    sys.exit("staged JAR does not match build output")
with zipfile.ZipFile(staged) as archive:
    bad_entry = archive.testzip()
    if bad_entry is not None:
        sys.exit(f"corrupt JAR entry: {bad_entry}")
    print(f"entries {len(archive.namelist())} testzip {bad_entry} sha256 {digest}")
PY
) || exit 3

if client_running; then
    echo "client started during validation, keeping the previous jar in place" >&2
    exit 2
fi
mv -f -- "$staged" "$DEST/$name" || exit 3

# Drop older 26.2 builds so the loader cannot pick two copies of this variant.
for old in "$DEST"/skbProfiTracker-*+26.2-fabric.jar; do
    [ "$old" = "$DEST/$name" ] || rm -f -- "$old" || exit 3
done
echo "deployed $DEST/$name"
echo "$verified"
