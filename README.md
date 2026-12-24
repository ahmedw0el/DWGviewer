# DWG Viewer

A free, open-source Android viewer for DWG and DXF drawings. No account, no upload, no subscription.

![Design preview of the home and viewer screens](docs/preview.png)

*Design preview with sample data, not a device screenshot.*

## Features
- Opens DWG (through LibreDWG) and DXF, also from your file manager with "Open with"
- Element and layer colors, blocks, text, dimensions and curves
- Pan, pinch to zoom, fit to screen
- Recent files, dark and light themes

Not yet: hatches, layer controls, paper space, measuring.

## Install
Download the APK from the latest **Build APK** run under the Actions tab. Android 7.0 or newer.

## Build
Push to GitHub. For APKs that update each other, add the repository secrets `KEYSTORE_BASE64` and `KEYSTORE_PASSWORD` (key alias `dwgviewer`). Never commit the key.

## Contributing
Issues and pull requests are welcome. Sample drawings that display wrongly are especially useful.

## License
GPL-3.0
