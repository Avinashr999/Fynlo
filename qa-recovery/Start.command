#!/bin/sh
set -eu
cd "$(dirname "$0")"
if test -x "/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java"; then
    exec "/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java" -Dfile.encoding=UTF-8 FynloRecovery.java
elif test -n "${JAVA_HOME:-}" && test -x "$JAVA_HOME/bin/java"; then
    exec "$JAVA_HOME/bin/java" -Dfile.encoding=UTF-8 FynloRecovery.java
else
    exec java -Dfile.encoding=UTF-8 FynloRecovery.java
fi
