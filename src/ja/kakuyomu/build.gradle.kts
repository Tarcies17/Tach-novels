plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "カクヨム (Kakuyomu 轻小说)"
extra["extClass"] = ".Kakuyomu"
extra["extPkgSuffix"] = "kakuyomu"
extra["extLang"] = "ja"
extra["extVersionCode"] = 3
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))
