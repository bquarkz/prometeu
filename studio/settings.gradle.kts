plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "prometeu-studio"

include("prometeu-infra")
include("prometeu-vfs")
include("prometeu-animation")
include("prometeu-asset-contracts")
include("prometeu-arena")
include("prometeu-arena-contracts")

include("prometeu-packer:prometeu-packer-api")
include("prometeu-packer:prometeu-packer-v1")


include("prometeu-compiler:frontends:prometeu-frontend-pbs")
include("prometeu-compiler:prometeu-compiler-core")
include("prometeu-compiler:prometeu-build-pipeline")
include("prometeu-compiler:prometeu-deps")
include("prometeu-compiler:prometeu-frontend-api")
include("prometeu-compiler:prometeu-frontend-registry")
include("prometeu-compiler:prometeu-irbackend-protobuf")

include("prometeu-studio-language-intelligence")
include("prometeu-studio-document")
include("prometeu-studio-api")
include("prometeu-studio-core")
include("prometeu-studio-ui-javafx")
include("prometeu-studio-ui-editor")

include("prometeu-app")

include("prometeu-architecture-tests")
