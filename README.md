# CameraApp

An Android camera for people who want control. Needs Android 11 or later.

The modes are at the top of the screen. The bar over the picture holds what applies in every mode: gallery, presets, timer, focus, steady, tilt-shift and lens. The shutter floats over the bottom of the picture. The settings of the mode you are in sit off the picture, with the zoom under them. While the camera records, all but the shutter goes away.

- **Zoom that holds.** The zoom stays where you set it. Video stabilisation and auto framing, which move the crop, are off. The padlock beside the zoom bar makes the app ignore stray pinches. Tap the number to go back to 1x. "Steady" turns on the lens's own stabiliser for handheld shots.
- **Focus.** A tap on "Focus" goes from auto to manual to far. Manual starts where autofocus had it and shows a slider, near at the left and far at the right. The distance is the lens's own reading, which is close but not exact.
- **Long exposure.** Type a time from 0.001 s to 60 min, and set an ISO and a blend. When the time is past what the sensor allows, or the scene is too bright, the app takes many frames and merges them.
  - *Smooth* averages: water, clouds, crowds.
  - *Trails* keeps the brightest value: car lights, stars.
  - *Add light* sums: dark scenes.
- **Long exposure as video.** "Save as" picks a photo or a video. "Each frame" is how much time goes into one video frame. Video plays at 30 frames a second.
  - *Blur video*: every video frame is its own long exposure.
  - *Build-up video*: one exposure, shown as it grows.
- **Time-lapse.** Takes a normal shot at the interval you type and plays them at 30 frames a second, until you stop it or for a set time. Focus and colour stay fixed; brightness follows the light.
- **Tilt-shift.** Makes a scene look like a small model. It sets how wide the sharp band is; drag on the preview to move it. The preview marks the blur; the saved file has it.
- **Gallery.** The button at the top left shows what you have taken, with a dot while something is new. Hold a shot to pick several and delete them. In a shot, tap to show or hide the controls, pinch or double tap to look closer, and swipe for the next.
- **Presets.** Set up the camera, tap "Presets" and save the settings under a name. A tap loads one; "Edit" updates, renames or deletes it. The ready-made ones cover stars, star trails, car lights, fireworks, water, crowds, clouds, sunsets and tiny cities.
- **Landscape.** Turn the phone and the controls move beside the picture.

Press the shutter again to stop early and keep what you have. The volume keys also press the shutter. Photos go to `DCIM/CameraApp`.

## Build

    ./gradlew testDebugUnitTest installDebug
