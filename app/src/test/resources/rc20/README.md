# RC20 station-list raster references

The four PNGs are synthetic Compose captures from candidate
`fd28d176f7e2811e8f8b2ae49b15ff9b9101398c`, GitHub Actions run 52195668278,
paired visual artifact 18010398253. They were inspected against the matching
approved browser images at both sizes and in both themes. They contain no
field data. The test compares four pixel crops covering the title and active
strip, source controls, station text and distances, and the independent save
rail. These four list images do not verify the virtual-services footer
or other workflow states.

The separate unsaved-station details image is from run 52199476983,
artifact 18012645636, commit `b29efa28e6b6aa339c2e34caed99b07263c4fceb`.
The 360 dp light PNG was inspected against the browser's unsaved-station
sheet. Its raster crops verify the title and distance, aligned metadata and
Save, and distinct Cancel and Switch now controls. Separate semantic
assertions check accessibility and click targets.

The separate browser/native geometry gate covers row ordering, fully visible
row count and 2 dp alignment. Regenerate candidate images in Actions and
review the paired output before changing an image or its comparison bounds.
