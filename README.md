# CameraApp

An Android camera for people who want control. Needs Android 11 or later.

The bar over the preview holds what applies in every mode: presets, timer, focus, steady and tilt-shift. Below the preview are the zoom, the settings of the mode you are in, the modes, and the shutter. While the camera records, all but the shutter goes away.

- **Zoom that holds.** The zoom stays where you set it. Video stabilisation and auto framing, which move the crop, are off. "Lock zoom" ignores stray pinches. Tap the number to go back to 1x. "Steady" turns on the lens's own stabiliser for handheld shots.
- **Long exposure.** Type a time from 0.001 s to 60 min, and set an ISO and a blend. When the time is past what the sensor allows, or the scene is too bright, the app takes many frames and merges them.
  - *Smooth* averages: water, clouds, crowds.
  - *Trails* keeps the brightest value: car lights, stars.
  - *Add light* sums: dark scenes.
- **Long exposure as video.** "Save as" picks a photo or a video. "Each frame" is how much time goes into one video frame. Video plays at 30 frames a second.
  - *Blur video*: every video frame is its own long exposure.
  - *Build-up video*: one exposure, shown as it grows.
- **Time-lapse.** Takes a normal shot at the interval you type and plays them at 30 frames a second, until you stop it or for a set time. Focus and colour stay fixed; brightness follows the light.
- **Tilt-shift.** Makes a scene look like a small model. It sets how wide the sharp band is; drag on the preview to move it. The preview marks the blur; the saved file has it.
- **Gallery.** The button by the shutter shows what you have taken. Pinch or double tap to look closer, swipe for the next, and share or delete from the top bar.
- **Presets.** Set up the camera, tap "Presets" and save the settings under a name. A tap loads one; "Edit" updates, renames or deletes it. Built-in ones cover stars, star trails, car lights, fireworks, water, crowds, clouds, sunsets and tiny cities.
- **Landscape.** Turn the phone and the controls move beside the preview.

Press the shutter again to stop early and keep what you have. The volume keys also press the shutter. Photos go to `DCIM/CameraApp`.

## Build

    ./gradlew testDebugUnitTest installDebug
