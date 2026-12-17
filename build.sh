#!/bin/sh
# Build evalmetrics.jar without Maven. Needs a JDK, version 17 or later.
set -eu
rm -rf build/classes
javac --release 17 -Xlint:all -Werror -d build/classes src/main/java/io/github/zips/evalmetrics/*.java
jar --create --file evalmetrics.jar --main-class io.github.zips.evalmetrics.Main -C build/classes .
echo "built evalmetrics.jar"
