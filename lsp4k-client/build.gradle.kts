plugins {
    id("lsp4k.multiplatform")
    id("lsp4k.publication")
}

kotlin {
    sourceSets {
        commonMain {
            dependencies {
                api(libs.jsonrpc4k.core)
                api(libs.jsonrpc4k.transport)
                api(projects.lsp4kProtocol)
                api(libs.kotlinx.coroutines.core)
            }
        }

        commonTest {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotest.assertions.core)
                implementation(libs.kotlinx.coroutines.test)
            }
        }

        jvmTest {
            dependencies {
                implementation(libs.kotest.runner.junit5)
            }
        }
    }
}
