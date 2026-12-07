# Local NMS Server JARs

Eidos compiles its version-specific NMS bridge modules against Mojang-mapped Paper/Leaf server JARs without committing server binaries to Git.

Place or cook the following binaries here (or override paths via Maven properties):

- `leaf-1.21.4.jar` (`-Deidos.nms.1_21_4=/path/to/leaf-1.21.4.jar`)
- `leaf-1.21.8.jar` (`-Deidos.nms.1_21_8=/path/to/leaf-1.21.8.jar`)
- `leaf-1.21.11.jar` (`-Deidos.nms.1_21_11=/path/to/leaf-1.21.11.jar`)
- `canvas-1.21.11.jar` (`-Deidos.nms.1_21_11_folia=/path/to/canvas-1.21.11.jar`)

To extract server JARs from Paperclip/Leaper distribution bundles in `libs/dist-server/`, run Maven without `-Dcook.skip=true` (see `cook-nms/Cook.java`).
