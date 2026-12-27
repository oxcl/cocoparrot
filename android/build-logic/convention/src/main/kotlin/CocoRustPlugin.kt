import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

/**
 * `coco.rust`: builds the crate in the app's rust/ folder into its native libraries, for arm64 phones and x86_64 simulators. Needs
 * cargo with the targets aarch64-linux-android and x86_64-linux-android, and the NDK [NDK] in the Android SDK (README, "Rust").
 */
class CocoRustPlugin : Plugin<Project> {
  override fun apply(target: Project): Unit = with(target) {
    val android = extensions.getByType<ApplicationAndroidComponentsExtension>()
    val build = tasks.register<CargoTask>("cargoBuild") {
      crate.set(layout.projectDirectory.dir("rust"))
      sources.from(layout.projectDirectory.dir("rust").asFileTree.matching { exclude("target/**") })
      work.set(layout.buildDirectory.dir("cargo"))
      sdk.set(android.sdkComponents.sdkDirectory)
      ndk.set(NDK)
    }
    android.onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(build, CargoTask::out) }
  }

  private companion object { const val NDK = "28.2.13676358" }
}

@CacheableTask
abstract class CargoTask : DefaultTask() {
  @get:Internal abstract val crate: DirectoryProperty
  @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection
  @get:Internal abstract val sdk: DirectoryProperty
  @get:Input abstract val ndk: Property<String>
  /** cargo's own folder, so that a second build is quick. */
  @get:Internal abstract val work: DirectoryProperty
  @get:OutputDirectory abstract val out: DirectoryProperty
  @get:Inject abstract val exec: ExecOperations

  @TaskAction fun run() {
    val bin = File(sdk.get().asFile, "ndk/${ndk.get()}/toolchains/llvm/prebuilt").listFiles()?.singleOrNull()?.resolve("bin")
      ?: error("The NDK ${ndk.get()} is missing: sdkmanager --install \"ndk;${ndk.get()}\"")
    val home = System.getProperty("user.home")
    out.get().asFile.deleteRecursively()
    for ((abi, target) in mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")) {
      exec.exec {
        workingDir(crate)
        environment("CARGO_TARGET_${target.uppercase().replace('-', '_')}_LINKER", File(bin, "${target}28-clang").path)
        // The same sources give the same bytes wherever they are built.
        environment("RUSTFLAGS", "--remap-path-prefix=${crate.get().asFile.path}=. --remap-path-prefix=$home=~")
        commandLine("cargo", "build", "--release", "--locked", "--target", target, "--target-dir", work.get().asFile.path)
      }.assertNormalExitValue()
      work.get().asFile.walkTopDown().maxDepth(3).filter { it.path.contains("/$target/release/") && it.extension == "so" }
        .forEach { it.copyTo(out.get().asFile.resolve(abi).resolve(it.name), overwrite = true) }
    }
  }
}
