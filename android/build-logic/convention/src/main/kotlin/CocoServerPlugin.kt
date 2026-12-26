import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register
import org.gradle.process.ExecOperations
import javax.inject.Inject

/**
 * `coco.server`: packs Coco Auth and the worker with the app's name into the APK (assets/server), so that the app can set
 * them up for the person (core:cloud, docs/OPEN.md); Coco AI too if that worker calls it. Needs `npm ci` in the repository's root.
 */
class CocoServerPlugin : Plugin<Project> {
  override fun apply(target: Project): Unit = with(target) {
    val repo = rootProject.layout.projectDirectory.dir("..")
    // Coco AI comes along with an app whose server calls it.
    val calls = providers.fileContents(repo.file("workers/${project.name}/wrangler.jsonc")).asText.get()
    val servers = listOfNotNull("auth", project.name, "ai".takeIf { "\"service\": \"coco-ai\"" in calls })
    val bundle = tasks.register<BundleServerTask>("bundleServer") {
      root.set(repo)
      workers.set(servers)
      version.set(providers.environmentVariable("VERSION_CODE").orElse("1"))
      sources.from(repo.file("package-lock.json"), repo.file("scripts/bundle-server.mjs"))
      for (dir in listOf("packages") + servers.map { "workers/$it" }) {
        sources.from(repo.dir(dir).asFileTree.matching { exclude("**/node_modules/**", "**/.wrangler/**", "**/test/**", "**/.dev.vars*", "**/*.md") })
      }
    }
    extensions.configure<ApplicationAndroidComponentsExtension> {
      onVariants { it.sources.assets?.addGeneratedSourceDirectory(bundle, BundleServerTask::out) }
    }
    dependencies.add("implementation", project(":core:cloud"))
  }
}

@CacheableTask
abstract class BundleServerTask : DefaultTask() {
  @get:Internal abstract val root: DirectoryProperty
  @get:Input abstract val workers: ListProperty<String>
  @get:Input abstract val version: Property<String>
  @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection
  @get:OutputDirectory abstract val out: DirectoryProperty
  @get:Inject abstract val exec: ExecOperations

  @TaskAction fun run() {
    exec.exec {
      workingDir(root)
      commandLine("node", "scripts/bundle-server.mjs", "--out", out.dir("server").get().asFile.path, "--version", version.get(), *workers.get().toTypedArray())
    }.assertNormalExitValue()
  }
}
