# Smooth Turning Circles

A RuneLite plugin for OSRS Sailing that renders your boat's mouse-guided turning circle as **one smooth, connected swept shape** instead of a series of separate overlapping rectangles.

Based on the original [Turning Circles](https://github.com/anmcgrath/turning-circles) plugin by `anmcgrath`.

![Turning Circle Example](images/circle_ex.png)

## Features

- **Smooth Connected Turning Shape:** Interpolates intermediate poses along a centripetal Catmull-Rom spline, sweeps the boat hull across substeps, unions them in world space, and smooths curved contours with clamped angle-preserving Chaikin corner cutting.
- **Collision / Obstacle Warning:** Checks the predicted turning path against scene collision flags and terrain heights (self-calibrated to the boat's water tile), tinting the path red and marking the first impact point if you will clip land, cliffs, rocks, or piers.
- **Reverse-Mode Color:** Automatically switches the turning circle to a distinct amber/orange warning color when sailing in reverse.
- **Boost-Expiry Marker:** Marks the exact spot along the predicted path where an active wind or crystal speed boost will run out.
- **Smooth Center Line & Tick Markers:** Enabled by default, with configurable **Direction Chevrons** or **Tick Dots** at each simulated tick along the path.
- **Fading & Tapering Boat Trail:** Optional wake ribbon behind your boat that smoothly fades and narrows toward the tail, tracked in absolute world coordinates so it stays anchored across chunk reloads.

## Building & Running

Requires JDK 11 (or set `JAVA_HOME` to a JDK 11 installation for Gradle 8.10).

```powershell
# Run tests and build plugin + runnable shadowJar
.\gradlew.bat test build shadowJar

# Launch RuneLite in developer mode (use the Jagex Auth sidebar panel for Jagex Accounts)
java -ea -jar build/libs/smooth-turning-circles-1.0-SNAPSHOT-all.jar --developer-mode
```
