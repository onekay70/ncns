#!/bin/sh
# Prints the path of the pinned Temurin JDK 27.0.1.1+4, downloading it into a
# cache outside the project (${FREECODE_TOOL_CACHE:-$HOME/.cache/freecode-deps/tools})
# when it is missing. Workspace restores clear that cache, so run this before
# ./mvnw on a fresh sandbox:
#
#   export JAVA_HOME="$(sh scripts/bootstrap-jdk.sh)"
#   export PATH="$JAVA_HOME/bin:$PATH"
#   export MAVEN_OPTS="-Djava.net.preferIPv6Addresses=true"
#   ./mvnw spring-boot:run
set -eu

JDK_VERSION="27.0.1.1+4"
TOOLS_DIR="${FREECODE_TOOL_CACHE:-$HOME/.cache/freecode-deps/tools}"
JDK_DIR="$TOOLS_DIR/jdk-$JDK_VERSION"
JDK_URL="https://api.adoptium.net/v3/binary/version/jdk-27.0.1.1%2B4/linux/x64/jdk/hotspot/normal/eclipse"

if [ ! -x "$JDK_DIR/bin/java" ]; then
    mkdir -p "$TOOLS_DIR"
    archive="$TOOLS_DIR/jdk-$JDK_VERSION.tar.gz"
    echo "Downloading Temurin JDK $JDK_VERSION into $TOOLS_DIR ..." >&2
    curl -fsSL --retry 3 -o "$archive" "$JDK_URL"
    tar -xzf "$archive" -C "$TOOLS_DIR"
    rm -f "$archive"
fi

if [ ! -x "$JDK_DIR/bin/java" ]; then
    echo "JDK $JDK_VERSION is still missing at $JDK_DIR" >&2
    exit 1
fi
printf '%s\n' "$JDK_DIR"
