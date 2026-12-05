#!/bin/sh
# Compiles the server into out/ and starts it. Extra arguments go to chat.Main.
# -sourcepath lets javac find every class Main and LoadTest need, in all sub-folders.
cd "$(dirname "$0")" || exit 1
mkdir -p out
javac -d out -sourcepath server/src server/src/chat/Main.java server/src/chat/perf/LoadTest.java || exit 1
java -cp out chat.Main "$@"
