plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "轻小说文库 (轻小说)"
extra["extClass"] = ".Wenku8"
extra["extPkgSuffix"] = "wenku8"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))
