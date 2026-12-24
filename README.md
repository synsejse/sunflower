# <img src="src/main/resources/assets/sunflower/icon.png" width="32" height="32" alt="" align="absmiddle"> Sunflower

Hardware ray tracing for **Minecraft 26.3** on Fabric, built on Minecraft’s native Vulkan renderer.

[![Sunlight through the vines of a suspension bridge over lily pads in Mosslorn](docs/screenshots/mosslorn.webp)](docs/screenshots/mosslorn.webp)

<a href="docs/screenshots/stonehill-morning.webp"><img src="docs/screenshots/stonehill-morning.webp" width="49%" alt="Morning light on the steps up to Stonehill Castle"></a>
<a href="docs/screenshots/stonehill-dusk.webp"><img src="docs/screenshots/stonehill-dusk.webp" width="49%" alt="Torches lighting the same steps at dusk under a starry pink sky"></a>

Noon in [Mosslorn][mosslorn] by Milkshake\_\_\_ · Morning and dusk at [Stonehill Castle][stonehill] by TryzzMC and team

## Run from source

Your GPU and driver must support Vulkan 1.4, `VK_KHR_ray_query` and `VK_KHR_acceleration_structure`.
Sodium and Distant Horizons don't work with Sunflower, [most other mods](docs/limitations.md#other-mods) do.

```sh
nix-shell --run "./gradlew runClient"
```

**F2** Photo mode · **F7** Toggle ray tracing · **F8** Toggle frame warp · **F9** Settings and profiles · **F10** Reload shaders

[Features](docs/features.md) · [Limitations](docs/limitations.md) · [Development](docs/development.md) · [Architecture](docs/architecture.md)

## License

Sunflower is [CC0-1.0](LICENSE) except for the following third-party work.

- EminGT owns the [Complementary Shaders](https://www.complementary.dev) assets `noise.png`, `cloud-water.png`,
  `materials/*.properties` and the formulas and constants credited in the shaders.
  **Do not redistribute them separately or in mod builds.**
- The compiled shaders contain code from NVIDIA's [RTXDI Library](https://github.com/NVIDIA-RTX/RTXDI-Library), under
  the NVIDIA RTX SDKs License. The build fetches it, and each jar carries the license.

[mosslorn]: https://www.planetminecraft.com/project/mosslorn-1000x1000-custom-abandoned-city-map-with-loot-lore-and-hundreds-of-secrets-to-find/
[stonehill]: https://www.planetminecraft.com/project/stonehill-castle-4407920/
