# CameraApp

An Android camera for people who want control. Needs Android 11 or later.

- **Zoom that holds.** The zoom stays where you set it. Video stabilisation and auto framing, which move the crop, are off. "Lock zoom" ignores stray pinches. "Steady" turns the lens's own stabiliser on for handheld shots.
- **Gallery.** The button by the shutter shows what you have taken. Pinch or double tap to look closer, swipe for the next, and share or delete from the top bar.
- **Time-lapse.** Takes a normal shot at the interval you type and plays them at 30 frames a second. Leave "For" empty to run until you press the shutter. Focus and colour stay fixed; brightness follows the light.
- **Tilt-shift.** Makes a scene look like a small model. "Tilt" sets how wide the sharp band is; drag on the preview to move it. It works in every mode. The preview marks the blur; the saved file has it.
- **Landscape.** Turn the phone and the controls move beside the preview.
- **Long exposure.** Type a time in minutes and seconds, from 0.001 s to 60 min. Set an ISO, a timer and a blend. When the time is past what the sensor allows, or the scene is too bright, the app takes many frames and merges them.
  - *Smooth* averages: water, clouds, crowds.
  - *Trails* keeps the brightest value: car lights, stars.
  - *Add light* sums: dark scenes.

- **Video.** In Long exposure, "Save" switches from a photo to a video. "Time" is how long to record, and "Each" is how much of it goes into one video frame. Video plays at 30 frames a second.
  - *Blur video*: every video frame is its own long exposure.
  - *Build-up*: one exposure, shown as it grows.

Press the shutter again to stop early and keep what you have. The volume keys also press the shutter. Photos go to `DCIM/CameraApp`.

## Build

    ./gradlew testDebugUnitTest installDebug
