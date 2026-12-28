pluginManagement {
    repositories {
        // 公网仓库必须排在私服前面: 私服 (mykmp-cn-shanghai) 在本机 TLS 握手直接被断,
        // Gradle 撞上传输错误就不再往后试, 后面 gradlePluginPortal 里的插件 marker
        // (foojay-resolver 等) 全部解析失败。私服保留为兜底, 只提供公网没有的构件。
        google()
        gradlePluginPortal()
        mavenCentral()
        maven {
            url = uri("https://mykmp-cn-shanghai.devops.aliyuncs.com/packages/api/protocol/maven/1585-release-a6wqiz")
            credentials {
                username = "5a59cbcd-8eca-4d13-bfef-b2524c554e8b"
                password = "6udwdad)zZp1"
            }
        }
    }
}

// build-logic 是独立的 included build，根 settings 里那个 foojay 解析器管不到它。
// 不加这行，本文件里 languageVersion=17 的工具链既检测不到也下载不了，配置阶段直接失败:
//   "Cannot find a Java installation ... matching: {languageVersion=17}
//    Toolchain download repositories have not been configured."
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        // 同上: 公网在前, 私服 TLS 挂了也不挡住 kotlin/AGP/compose 这些公共构件。
        google()
        mavenCentral()
        gradlePluginPortal()
        maven {
            url = uri("https://mykmp-cn-shanghai.devops.aliyuncs.com/packages/api/protocol/maven/1585-release-a6wqiz")
            credentials {
                username = "5a59cbcd-8eca-4d13-bfef-b2524c554e8b"
                password = "6udwdad)zZp1"
            }
        }
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "legado-build-logic"
