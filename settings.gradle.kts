pluginManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        google()
        maven("https://api.xposed.info/")
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        mavenLocal()
        mavenCentral()
        google()
        maven("https://api.xposed.info/")
    }
}
rootProject.name = "HyperKit"
include(":app")
