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
        google()
        mavenCentral()
        maven(url = "https://jitpack.io")
    }
}

rootProject.name = "tachimanga-novel-extensions"

include(":lib:novel-renderer")
include(":lib:novel-source")

include(":ext-bilinovel")
project(":ext-bilinovel").projectDir = file("src/zh/bilinovel")

include(":ext-wenku8")
project(":ext-wenku8").projectDir = file("src/zh/wenku8")

include(":ext-esjzone")
project(":ext-esjzone").projectDir = file("src/zh/esjzone")

include(":ext-hikarinagi")
project(":ext-hikarinagi").projectDir = file("src/zh/hikarinagi")

include(":ext-syosetu")
project(":ext-syosetu").projectDir = file("src/ja/syosetu")
