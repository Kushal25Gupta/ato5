#!/bin/sh
set -eu
cd "$(dirname "$0")"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
src=src/main/java/app/fivemore/alarm
javac --release 8 -Xlint:-options -d "$out" "$src/Planner.java" "$src/Repeat.java" "$src/PickupCalendar.java" "$src/LocationMath.java" src/test/java/app/fivemore/alarm/*.java
java -cp "$out" app.fivemore.alarm.PlannerTest
java -cp "$out" app.fivemore.alarm.RepeatTest
java -cp "$out" app.fivemore.alarm.PickupCalendarTest
java -cp "$out" app.fivemore.alarm.LocationMathTest
