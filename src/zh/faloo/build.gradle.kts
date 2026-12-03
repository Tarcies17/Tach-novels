plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "飞卢小说网 (同人轻小说)"
extra["extClass"] = ".Faloo"
extra["extPkgSuffix"] = "faloo"
extra["extLang"] = "zh"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))
