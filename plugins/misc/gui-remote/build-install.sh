#!/bin/bash
# Build the gui-remote plugin and install it into the local Hop 2.20.0
set -e
SRC=/Users/el/Desktop/code/github/hop
HOP_HOME=/Users/el/Desktop/etl/hop
DEST=$HOP_HOME/plugins/misc/gui-remote

cd "$SRC"
# -am also builds the required modules (slow the first time); drop -am afterwards to speed up
./mvnw -q -pl plugins/misc/gui-remote -am -DskipTests -Dmaven.javadoc.skip=true install

JAR=$(ls plugins/misc/gui-remote/target/hop-misc-gui-remote-*.jar | grep -v sources | head -1)
mkdir -p "$DEST"
cp "$JAR" "$DEST/"
cp plugins/misc/gui-remote/src/main/resources/version.xml "$DEST/" 2>/dev/null || true
echo "Installed: $DEST/$(basename "$JAR")"
echo "Restart Hop GUI; ~/.hop-gui-remote.json should be created on startup"
