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

include(":ext-lightnovel")
project(":ext-lightnovel").projectDir = file("src/zh/lightnovel")

include(":ext-lnovel")
project(":ext-lnovel").projectDir = file("src/zh/lnovel")

include(":ext-wenku8")
project(":ext-wenku8").projectDir = file("src/zh/wenku8")

include(":ext-esjzone")
project(":ext-esjzone").projectDir = file("src/zh/esjzone")

include(":ext-hikarinagi")
project(":ext-hikarinagi").projectDir = file("src/zh/hikarinagi")

include(":ext-biliwenku")
project(":ext-biliwenku").projectDir = file("src/zh/biliwenku")

include(":ext-wowenku")
project(":ext-wowenku").projectDir = file("src/zh/wowenku")

include(":ext-sfacg")
project(":ext-sfacg").projectDir = file("src/zh/sfacg")

include(":ext-piaotia")
project(":ext-piaotia").projectDir = file("src/zh/piaotia")

include(":ext-quanben")
project(":ext-quanben").projectDir = file("src/zh/quanben")

include(":ext-faloo")
project(":ext-faloo").projectDir = file("src/zh/faloo")

include(":ext-syosetu")
project(":ext-syosetu").projectDir = file("src/ja/syosetu")

include(":ext-kakuyomu")
project(":ext-kakuyomu").projectDir = file("src/ja/kakuyomu")

include(":ext-alphapolis")
project(":ext-alphapolis").projectDir = file("src/ja/alphapolis")

include(":ext-noveldays")
project(":ext-noveldays").projectDir = file("src/ja/noveldays")
