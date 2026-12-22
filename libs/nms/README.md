# Local NMS Server JARs

Eidos compiles its version-specific NMS bridge modules against Mojang-mapped Paper/Leaf server JARs without committing server binaries to Git.

Place or cook the following binaries here (or override paths via Maven properties):

- `leaf-1.21.4.jar` (`-Deidos.nms.1_21_4=/path/to/leaf-1.21.4.jar`)
- `leaf-1.21.11.jar` (`-Deidos.nms.1_21_11=/path/to/leaf-1.21.11.jar`)
- `leaf-26.3.jar` (`-Deidos.nms.26_3=/path/to/leaf-26.3.jar`)

To extract server JARs from Paperclip/Leaper distribution bundles in `libs/dist-server/`, run Maven without `-Dcook.skip=true` (see `cook-nms/src/main/java/me/stella/eidos/cook/nms/cli/CookNmsMain.java`).
