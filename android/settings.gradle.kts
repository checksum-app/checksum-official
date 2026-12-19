pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Checksum's own build of ONNX Runtime (third_party/onnxruntime/README.md)
        exclusiveContent {
            forRepository { maven { url = uri("third_party/onnxruntime/maven") } }
            filter { includeGroup("app.dac.thirdparty") }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "DivideAndConquer"
include(":app")
// Phase 2: features as plugins. The API is what a plugin may see; each plugin is its own module.
include(":plugin-api")
include(":plugins:receipts")
include(":plugins:upi")
include(":plugins:cloud")
include(":plugins:splitwise")
