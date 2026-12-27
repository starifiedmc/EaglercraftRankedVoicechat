#!/usr/bin/env bash
# Needs JDK 25, fetch-libs.sh and the Simple Voice Chat Bukkit jar in libs/.
set -euo pipefail
cd "$(dirname "$0")"
VERSION=1.0.0
SRC=$(find src/main/java -name '*.java')
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=";" ;; *) S=":" ;; esac
rm -rf build && mkdir -p build/classes build/check
javac --release 21 -Xlint:deprecation -cp "libs/1.21/*${S}libs/*" -d build/classes $SRC
javac --release 21 -nowarn -cp "libs/26.2/*${S}libs/*" -d build/check $SRC
sed "s/\${version}/$VERSION/" src/main/resources/plugin.yml > build/classes/plugin.yml
jar --create --file "build/ERV-$VERSION.jar" -C build/classes .
echo "built build/ERV-$VERSION.jar"
