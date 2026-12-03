plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

extra["extName"] = "小説家になろう (轻小说)"
extra["extClass"] = ".Syosetu"
extra["extPkgSuffix"] = "syosetu"
extra["extLang"] = "ja"
extra["extVersionCode"] = 1
extra["isNsfw"] = false

apply(from = rootProject.file("common-ext.gradle"))
