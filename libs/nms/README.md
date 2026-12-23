# Local NMS Server JARs

Eidos compiles its version-specific NMS bridge modules against Mojang-mapped Paper/Leaf server JARs without committing server binaries to Git.

Place or cook the binaries of the build you run here (or override paths via Maven properties):

| Build | Jar | Override |
|---|---|---|
| default (1.21), JDK 21 | `leaf-1.21.4.jar` | `-Deidos.nms.1_21_4=/path/to/leaf-1.21.4.jar` |
| default (1.21), JDK 21 | `leaf-1.21.11.jar` | `-Deidos.nms.1_21_11=/path/to/leaf-1.21.11.jar` |
| `-Dmc=26`, JDK 25 | `leaf-26.3.jar` | `-Deidos.nms.26_3=/path/to/leaf-26.3.jar` |

The default build needs no 26.3 jar, and the 26 build needs no 1.21 jar.

To extract server JARs from Paperclip/Leaper distribution bundles in `libs/dist-server/`, run Maven without `-Dcook.skip=true` (see `cook-nms/src/main/java/me/stella/eidos/cook/nms/cli/CookNmsMain.java`).
