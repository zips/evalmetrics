#!/bin/sh
# Compile and run the tests. Needs a JDK, version 17 or later.
set -eu
rm -rf build/test
javac --release 17 -Xlint:all -Werror -d build/test \
    src/main/java/io/github/zips/evalmetrics/*.java src/test/java/io/github/zips/evalmetrics/*.java
java -cp build/test io.github.zips.evalmetrics.MetricsTest
