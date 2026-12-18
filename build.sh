#!/bin/sh
set -e
cd "$(dirname "$0")"
rm -rf bin && mkdir bin
javac --release 8 -encoding UTF-8 -cp lib/gson-2.10.jar -d bin src/mcauthd/*.java
(cd bin && jar xf ../lib/gson-2.10.jar && rm -rf META-INF)
cp -r src/web bin/web
cp -r licenses bin/licenses
cp -r src/agent bin/agent
cp -r src/skin bin/skin
jar cfe mcauthd.jar mcauthd.Main -C bin .
echo "Built mcauthd.jar"
